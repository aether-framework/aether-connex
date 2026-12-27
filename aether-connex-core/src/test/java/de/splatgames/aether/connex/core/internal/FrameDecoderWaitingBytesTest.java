package de.splatgames.aether.connex.core.internal;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.SplittableRandom;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a connection keeps for the bytes of a frame that has not arrived in full.
 *
 * <p>The bytes wait in the decoder's cumulation buffer, which after a large read is the large read
 * buffer itself or a buffer grown to hold everything that arrived in one go. These tests read the
 * capacity of that buffer after each read and hold it to a bound of the waiting bytes' own size:
 * twice what waits, plus {@link FrameDecoder#SPARE_CAPACITY}.
 */
class FrameDecoderWaitingBytesTest {

    private static final int FRAME_LIMIT = 1024;

    private static final long SEED = 20261226L;

    private static final int TRIALS = 300;

    @Test
    void aFewBytesWaitingAfterManyFramesKeepABufferOfTheirOwnSize() {
        final FrameDecoder decoder = new FrameDecoder(FRAME_LIMIT);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        // Many small frames and then the first three bytes of a frame of the full limit, in one read
        // buffer of the size a busy socket reads into.
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        final List<String> sent = new ArrayList<>();
        for (int frame = 0; frame < 20_000; frame++) {
            final byte[] payload = payloadOf(8, frame);
            stream.writeBytes(framed(payload));
            sent.add(hex(payload));
        }
        final byte[] last = framed(payloadOf(FRAME_LIMIT, 7));
        stream.write(last, 0, 3);
        final ByteBuf read = Unpooled.buffer(256 * 1024).writeBytes(stream.toByteArray());
        try {
            channel.writeInbound(read);

            assertThat(drain(channel)).as("every complete frame is delivered").isEqualTo(sent);
            assertThat(decoder.cumulatedBytes()).as("the start of the last frame waits").isEqualTo(3);
            assertThat(decoder.cumulationCapacity())
                    .as("three waiting bytes keep a buffer of about their own size")
                    .isLessThanOrEqualTo(2 * 3 + FrameDecoder.SPARE_CAPACITY);
            assertThat(read.refCnt()).as("the large read buffer is handed back").isZero();

            channel.writeInbound(Unpooled.wrappedBuffer(last, 3, last.length - 3));

            assertThat(drain(channel)).as("the frame completes from the bytes that were moved")
                    .containsExactly(hex(payloadOf(FRAME_LIMIT, 7)));
            assertThat(decoder.cumulationCapacity()).as("nothing waits, and nothing is kept").isZero();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aFrameArrivingInPiecesIsNotCopiedOnEveryRead() {
        final FrameDecoder decoder = new FrameDecoder(FrameDecoder.LARGEST_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final byte[] frame = framed(payloadOf(64 * 1024, 3));
        try {
            int capacityBefore = -1;
            int copies = 0;
            for (int start = 0; start < frame.length - 1; start += 1000) {
                final int length = Math.min(1000, frame.length - 1 - start);
                channel.writeInbound(Unpooled.wrappedBuffer(frame, start, length));
                if (decoder.cumulationCapacity() < capacityBefore) {
                    copies++;
                }
                capacityBefore = decoder.cumulationCapacity();
            }

            assertThat(copies).as("a growing frame stays in the buffer that grows with it").isZero();
            assertThat(decoder.cumulatedBytes()).isEqualTo(frame.length - 1);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    /**
     * For streams of frames of random lengths, cut into reads at random places and delivered in read
     * buffers with random room to spare: every frame arrives as it was sent, and after every read the
     * buffer kept for the waiting bytes is at most twice their number plus the spare capacity.
     */
    @Test
    void afterEveryReadTheBufferKeptIsBoundedByTheBytesThatWait() {
        final SplittableRandom random = new SplittableRandom(SEED);
        for (int trial = 1; trial <= TRIALS; trial++) {
            final int limit = 1 + random.nextInt(4096);
            final FrameDecoder decoder = new FrameDecoder(limit);
            final EmbeddedChannel channel = new EmbeddedChannel(decoder);
            final ByteArrayOutputStream stream = new ByteArrayOutputStream();
            final List<String> sent = new ArrayList<>();
            final int frames = 1 + random.nextInt(200);
            for (int frame = 0; frame < frames; frame++) {
                final byte[] payload = payloadOf(random.nextInt(limit + 1), frame);
                stream.writeBytes(framed(payload));
                sent.add(hex(payload));
            }
            final byte[] bytes = stream.toByteArray();
            final List<String> received = new ArrayList<>();
            try {
                int start = 0;
                while (start < bytes.length) {
                    final int length = 1 + random.nextInt(Math.min(bytes.length - start, 1 + random.nextInt(20_000)));
                    final ByteBuf read = Unpooled.buffer(length + random.nextInt(64 * 1024))
                            .writeBytes(bytes, start, length);
                    channel.writeInbound(read);
                    received.addAll(drain(channel));
                    start += length;

                    final int waiting = decoder.cumulatedBytes();
                    assertThat(decoder.cumulationCapacity())
                            .as("trial %d from seed %d: capacity kept for %d waiting bytes", trial, SEED, waiting)
                            .isLessThanOrEqualTo(2 * waiting + FrameDecoder.SPARE_CAPACITY);
                }
                assertThat(received).as("trial %d from seed %d", trial, SEED).isEqualTo(sent);
                assertThat(decoder.cumulatedBytes()).isZero();
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    private static @NotNull List<String> drain(final @NotNull EmbeddedChannel channel) {
        final List<String> frames = new ArrayList<>();
        for (ByteBuf frame = channel.readInbound(); frame != null; frame = channel.readInbound()) {
            try {
                final byte[] bytes = new byte[frame.readableBytes()];
                frame.getBytes(frame.readerIndex(), bytes);
                frames.add(hex(bytes));
            } finally {
                frame.release();
            }
        }
        return frames;
    }

    private static byte @NotNull [] framed(final byte @NotNull [] payload) {
        final ByteArrayOutputStream frame = new ByteArrayOutputStream();
        int remaining = payload.length;
        while ((remaining & ~0x7F) != 0) {
            frame.write((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        frame.write(remaining);
        frame.writeBytes(payload);
        return frame.toByteArray();
    }

    private static byte @NotNull [] payloadOf(final int length, final int salt) {
        final byte[] payload = new byte[length];
        for (int index = 0; index < length; index++) {
            payload[index] = (byte) (index + salt);
        }
        return payload;
    }

    private static @NotNull String hex(final byte @NotNull [] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
