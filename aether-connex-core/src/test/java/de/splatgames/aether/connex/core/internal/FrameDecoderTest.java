package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.AbstractByteBufAllocator;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FrameDecoderTest {

    private static final int MAX_FRAME_LENGTH = 64 * 1024;

    private static final long SEED = 20260101L;

    private static final int SPLIT_TRIALS = 200;

    private static final int ARBITRARY_TRIALS = 500;

    private static final int READS_AFTER_A_REFUSAL = 256;

    // The three codes the class javadoc declares terminal. AC2004 is not among them: it means "wait
    // for more bytes" and escaping decode would be the framing bug, not a refusal.
    private static final List<DiagnosticCode> TERMINAL_CODES = List.of(
            Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG,
            Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL,
            Diagnostics.FRAME_LENGTH_EXCEEDS_LIMIT);

    // Every payload length at which the length prefix changes width, either side of each boundary,
    // so a stream carries the one-, two- and three-byte spellings of a length in the same run.
    private static final int[] PAYLOAD_LENGTHS = {0, 1, 2, 127, 128, 129, 300, 16_383, 16_384};

    @Test
    void aFrameThatHasArrivedInFullIsDeliveredAsItsPayload() {
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);

        channel.writeInbound(Unpooled.wrappedBuffer(framed(payloadOf(5))));

        assertThat(drain(channel)).containsExactly(hexOf(payloadOf(5)));
        channel.finishAndReleaseAll();
    }

    @Test
    void aFrameThatDeclaresNoPayloadIsDeliveredAsAnEmptyFrame() {
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);

        channel.writeInbound(Unpooled.wrappedBuffer(framed(payloadOf(0))));

        assertThat(drain(channel)).containsExactly("");
        channel.finishAndReleaseAll();
    }

    @Test
    void everyEmptyFrameIsDeliveredAsTheSharedEmptyBufferAndPinsNothing() {
        final FrameDecoder decoder = new FrameDecoder(MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        final ByteBuf bytes = Unpooled.buffer().writeZero(64);
        final List<Object> frames = new ArrayList<>();

        while (bytes.isReadable()) {
            decoder.decode(context, bytes, frames);
        }

        assertThat(frames).hasSize(64).allSatisfy(frame -> assertThat(frame).isSameAs(Unpooled.EMPTY_BUFFER));
        assertThat(bytes.refCnt()).as("sixty-four empty frames pinned the buffer they were cut from").isOne();
        bytes.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void aFrameWithAPayloadKeepsTheBufferItWasCutFromAliveUntilItIsReleased() {
        final FrameDecoder decoder = new FrameDecoder(MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        final ByteBuf bytes = Unpooled.buffer().writeBytes(framed(payloadOf(5)));
        final List<Object> frames = new ArrayList<>();

        decoder.decode(context, bytes, frames);

        assertThat(bytes.refCnt()).as("a frame is a view over the bytes that carried it").isEqualTo(2);
        ((ByteBuf) frames.get(0)).release();
        assertThat(bytes.refCnt()).as("releasing the frame hands those bytes back").isOne();
        bytes.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void nothingIsDeliveredUntilTheLastByteOfAFrameHasArrived() {
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);
        final byte[] frame = framed(payloadOf(9));

        channel.writeInbound(Unpooled.wrappedBuffer(frame, 0, frame.length - 1));
        assertThat(drain(channel)).isEmpty();
        channel.writeInbound(Unpooled.wrappedBuffer(frame, frame.length - 1, 1));

        assertThat(drain(channel)).containsExactly(hexOf(payloadOf(9)));
        channel.finishAndReleaseAll();
    }

    @Test
    void aTruncatedLengthPrefixLeavesTheReaderIndexWhereItWas() {
        final FrameDecoder decoder = new FrameDecoder(MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        // Three bytes are already read, so a reader index restored to zero would pass by accident.
        final ByteBuf bytes = Unpooled.buffer().writeBytes(new byte[]{1, 2, 3}).skipBytes(3).writeByte(0x80);
        final List<Object> frames = new ArrayList<>();

        decoder.decode(context, bytes, frames);

        assertThat(bytes.readerIndex()).isEqualTo(3);
        assertThat(frames).isEmpty();
        assertThat(channel.isOpen()).isTrue();
        bytes.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void aLengthPrefixWhosePayloadHasNotArrivedYetLeavesTheReaderIndexBeforeThePrefix() {
        final FrameDecoder decoder = new FrameDecoder(MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        // A frame already read sits in front, so a reader index restored to zero would pass by accident.
        final ByteBuf bytes = Unpooled.buffer()
                .writeBytes(framed(payloadOf(3)))
                .skipBytes(4)
                .writeBytes(varIntOf(300))
                .writeBytes(payloadOf(4));
        final List<Object> frames = new ArrayList<>();

        decoder.decode(context, bytes, frames);

        assertThat(bytes.readerIndex()).isEqualTo(4);
        assertThat(frames).isEmpty();
        assertThat(channel.isOpen()).isTrue();
        bytes.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void aNonCanonicalLengthPrefixLeavesNoByteBehindForALaterReadToFind() {
        final FrameDecoder decoder = new FrameDecoder(MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        // A frame already read sits in front, so a decoder that rewound would be visible.
        final ByteBuf bytes = Unpooled.buffer()
                .writeBytes(framed(payloadOf(3)))
                .skipBytes(4)
                .writeBytes(new byte[]{(byte) 0x81, 0x00, 0x2A});
        final List<Object> frames = new ArrayList<>();

        decoder.decode(context, bytes, frames);

        assertThat(bytes.readableBytes()).as("the refused bytes are given up, not left to be read again").isZero();
        assertThat(bytes.readerIndex()).isEqualTo(bytes.writerIndex());
        assertThat(frames).isEmpty();
        bytes.release();
        assertThatThrownBy(channel::finishAndReleaseAll)
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2001");
    }

    @Test
    void anOverLongFrameLeavesNoByteBehindForALaterReadToFind() {
        final FrameDecoder decoder = new FrameDecoder(64);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        // A frame already read sits in front, so a decoder that rewound would be visible.
        final ByteBuf bytes = Unpooled.buffer()
                .writeBytes(framed(payloadOf(3)))
                .skipBytes(4)
                .writeBytes(varIntOf(1000))
                .writeBytes(payloadOf(6));
        final List<Object> frames = new ArrayList<>();

        decoder.decode(context, bytes, frames);

        assertThat(bytes.readableBytes()).as("the refused bytes are given up, not left to be read again").isZero();
        assertThat(bytes.readerIndex()).isEqualTo(bytes.writerIndex());
        assertThat(frames).isEmpty();
        bytes.release();
        assertThatThrownBy(channel::finishAndReleaseAll)
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");
    }

    @Test
    void nothingHasBeenAllocatedAtTheMomentANonCanonicalFrameLengthIsRefused() {
        final CountingAllocator allocator = new CountingAllocator();
        final ViolationWatch watch = new ViolationWatch(allocator);
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder(MAX_FRAME_LENGTH), watch);
        channel.config().setAllocator(allocator);
        // A length of one, spelled in two bytes with a padding continuation group.
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x81, 0x00, 0x2A});

        assertThatThrownBy(() -> channel.writeInbound(bytes))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2001");

        assertThat(watch.buffersWhenReported())
                .as("the refusal is reported before anything is allocated, not after")
                .isZero();
        assertThat(channel.isOpen()).isFalse();
        assertThat(drain(channel)).isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void nothingHasBeenAllocatedAtTheMomentAFrameLongerThanTheLimitIsRefused() {
        final CountingAllocator allocator = new CountingAllocator();
        final ViolationWatch watch = new ViolationWatch(allocator);
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder(64), watch);
        channel.config().setAllocator(allocator);
        final ByteBuf bytes = Unpooled.wrappedBuffer(varIntOf(1000));

        assertThatThrownBy(() -> channel.writeInbound(bytes))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011")
                .hasMessageContaining("1000")
                .hasMessageContaining("64");

        assertThat(watch.buffersWhenReported())
                .as("the refusal is reported before anything is allocated, not after")
                .isZero();
        assertThat(channel.isOpen()).isFalse();
        channel.finishAndReleaseAll();
    }

    @Test
    void theAllocationCounterSeesEveryBufferTheChannelsAllocatorHandsOut() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);
        channel.config().setAllocator(allocator);

        final ByteBuf taken = channel.alloc().buffer(8);

        assertThat(allocator.buffers()).isOne();
        taken.release();
        channel.finishAndReleaseAll();
    }

    @Test
    void theAllocationCounterIsReadWhenAViolationIsReportedRatherThanWhenTheTestEnds() {
        final CountingAllocator allocator = new CountingAllocator();
        final ViolationWatch watch = new ViolationWatch(allocator);
        final EmbeddedChannel channel = new EmbeddedChannel(watch);
        channel.config().setAllocator(allocator);

        final ByteBuf taken = channel.alloc().buffer(8);
        channel.pipeline().fireExceptionCaught(new ProtocolViolationException(
                Diagnostics.FRAME_LENGTH_EXCEEDS_LIMIT, "A violation raised by this test."));

        assertThat(watch.buffersWhenReported()).isOne();
        taken.release();
        assertThatThrownBy(channel::finishAndReleaseAll)
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");
    }

    @Test
    void aLengthPrefixThatHasNotEndedWithinThreeBytesIsRefusedRatherThanWaitingForAFourth() {
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80});

        assertThatThrownBy(() -> channel.writeInbound(bytes))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2000");

        assertThat(channel.isOpen()).isFalse();
        assertThat(drain(channel)).isEmpty();
        channel.finishAndReleaseAll();
    }

    // Exactness here is the decision ADR-043 recorded and not incidental strictness: a private
    // subtype of ProtocolViolationException nested in PacketBuffer would halve that read's
    // compiled size and fail these two shapes, and it was refused for want of anything observing
    // the saving.
    @Test
    void aViolationFromTheLengthPrefixReadIsTheFrameworksOwnTypeRatherThanASpecialization() {
        final EmbeddedChannel overLong = channelWith(MAX_FRAME_LENGTH);
        final EmbeddedChannel nonCanonical = channelWith(MAX_FRAME_LENGTH);

        assertThatThrownBy(() -> overLong.writeInbound(
                Unpooled.wrappedBuffer(new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80})))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2000");
        assertThatThrownBy(() -> nonCanonical.writeInbound(
                Unpooled.wrappedBuffer(new byte[]{(byte) 0x81, 0x00, 0x2A})))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2001");

        overLong.finishAndReleaseAll();
        nonCanonical.finishAndReleaseAll();
    }

    @Test
    void anOverLongFrameClosesTheConnectionAndTheWellFormedFrameBehindItIsNeverDelivered() {
        final EmbeddedChannel channel = channelWith(64);
        final ByteBuf bytes = Unpooled.buffer()
                .writeBytes(varIntOf(1000))
                .writeBytes(framed(payloadOf(4)));

        assertThatThrownBy(() -> channel.writeInbound(bytes))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");

        assertThat(channel.isOpen()).isFalse();
        assertThat(drain(channel)).isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void aRefusedConnectionStopsReadingRatherThanOnlyClosing() {
        final EmbeddedChannel channel = new EmbeddedChannel(new DeferredClose(), new FrameDecoder(64));
        assertThat(channel.config().isAutoRead()).as("a connection reads by default").isTrue();

        assertThatThrownBy(() -> channel.writeInbound(Unpooled.wrappedBuffer(varIntOf(1000))))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");

        assertThat(channel.config().isAutoRead()).as("a refused connection asks for no more bytes").isFalse();
        channel.finishAndReleaseAll();
    }

    @Test
    void theBytesOfARefusedFrameAreReleasedWithoutWaitingForTheCloseToComplete() {
        final EmbeddedChannel channel = new EmbeddedChannel(new DeferredClose(), new FrameDecoder(64));
        final ByteBuf bytes = Unpooled.buffer()
                .writeBytes(varIntOf(1000))
                .writeBytes(framed(payloadOf(4)));

        assertThatThrownBy(() -> channel.writeInbound(bytes))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");

        assertThat(channel.isOpen()).as("the close has been deferred and has not happened").isTrue();
        assertThat(bytes.refCnt()).isZero();
        channel.finishAndReleaseAll();
    }

    @Test
    void bytesThatKeepArrivingAfterARefusalAreNotHeldWhileTheCloseIsDeferred() {
        final CountingAllocator allocator = new CountingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new DeferredClose(), new FrameDecoder(64));
        channel.config().setAllocator(allocator);

        assertThatThrownBy(() -> channel.writeInbound(Unpooled.wrappedBuffer(varIntOf(1000))))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");

        for (int read = 1; read <= READS_AFTER_A_REFUSAL; read++) {
            final ByteBuf arriving = Unpooled.wrappedBuffer(payloadOf(1024));
            channel.writeInbound(arriving);
            assertThat(arriving.refCnt()).as("read %d of %d after the refusal", read, READS_AFTER_A_REFUSAL)
                    .isZero();
        }

        assertThat(allocator.buffers())
                .as("a quarter of a megabyte arrived after the refusal and none of it was cumulated")
                .isZero();
        assertThat(drain(channel)).isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void theBytesOfARefusedFrameAreNotReplayedDownstreamWhenTheDecoderIsRemoved() {
        final FrameDecoder decoder = new FrameDecoder(64);
        final EmbeddedChannel channel = new EmbeddedChannel(new DeferredClose(), decoder);
        final ByteBuf bytes = Unpooled.buffer()
                .writeBytes(varIntOf(1000))
                .writeBytes(framed(payloadOf(4)));

        assertThatThrownBy(() -> channel.writeInbound(bytes))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");
        channel.pipeline().remove(decoder);

        assertThat((Object) channel.readInbound()).as("a refusal leaves nothing to replay").isNull();
        assertThat(bytes.refCnt()).isZero();
        channel.finishAndReleaseAll();
    }

    @Test
    void aFrameOfExactlyTheLimitIsDelivered() {
        final EmbeddedChannel channel = channelWith(64);

        channel.writeInbound(Unpooled.wrappedBuffer(framed(payloadOf(64))));

        assertThat(drain(channel)).containsExactly(hexOf(payloadOf(64)));
        channel.finishAndReleaseAll();
    }

    @Test
    void oneByteMoreThanTheLimitIsRefused() {
        final EmbeddedChannel channel = channelWith(64);
        final ByteBuf bytes = Unpooled.wrappedBuffer(framed(payloadOf(65)));

        assertThatThrownBy(() -> channel.writeInbound(bytes))
                .isExactlyInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("AC2011");

        assertThat(drain(channel)).isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void aConnectionHoldsAtMostTwiceTheFrameLimitWhileAFrameArrivesAndOneWaitingByteKeepsNoMore() {
        final CountingAllocator allocator = new CountingAllocator();
        final FrameDecoder decoder = new FrameDecoder(MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        channel.config().setAllocator(allocator);
        // A frame that fills the limit, and the first byte of a frame the peer never finishes.
        final ByteArrayOutputStream written = new ByteArrayOutputStream();
        written.writeBytes(framed(payloadOf(MAX_FRAME_LENGTH)));
        written.write(1);
        final byte[] stream = written.toByteArray();
        final int firstDelivery = 30_000;

        channel.writeInbound(Unpooled.wrappedBuffer(stream, 0, firstDelivery));
        channel.writeInbound(Unpooled.wrappedBuffer(stream, firstDelivery, stream.length - firstDelivery));

        assertThat(drain(channel)).containsExactly(hexOf(payloadOf(MAX_FRAME_LENGTH)));
        assertThat(allocator.largestCapacity())
                .as("the buffer a frame is cumulated into outgrows the frame limit and is bounded by twice it")
                .isGreaterThan(MAX_FRAME_LENGTH)
                .isLessThanOrEqualTo(2 * MAX_FRAME_LENGTH);
        assertThat(allocator.largest().refCnt())
                .as("one unfinished byte does not keep it: the byte waits in a buffer of its own size")
                .isZero();
        assertThat(decoder.cumulatedBytes()).isOne();
        assertThat(decoder.cumulationCapacity()).isLessThanOrEqualTo(2 + FrameDecoder.SPARE_CAPACITY);

        channel.finishAndReleaseAll();
        assertThat(decoder.cumulationCapacity()).as("closing the connection hands that one back too").isZero();
    }

    @Test
    void theSameStreamDeliveredOneByteAtATimeDecodesIntoTheSameFrames() {
        final List<byte[]> payloads = new ArrayList<>();
        for (final int length : PAYLOAD_LENGTHS) {
            payloads.add(payloadOf(length));
        }
        final byte[] stream = streamOf(payloads);

        assertThat(framesFrom(List.of(stream)))
                .as("the whole stream in one delivery")
                .isEqualTo(hexOf(payloads));
        assertThat(framesFrom(singleBytesOf(stream)))
                .as("the same stream, one byte per delivery")
                .isEqualTo(hexOf(payloads));
    }

    @Test
    void theSameStreamDecodesIdenticallyUnderEverySplitTheseTrialsChoose() {
        final Random random = new Random(SEED);

        for (int trial = 1; trial <= SPLIT_TRIALS; trial++) {
            final List<byte[]> payloads = payloadsFor(random);
            final byte[] stream = streamOf(payloads);
            final List<String> expected = hexOf(payloads);

            assertThat(framesFrom(List.of(stream)))
                    .as("trial %d of %d from seed %d, delivered whole", trial, SPLIT_TRIALS, SEED)
                    .isEqualTo(expected);
            assertThat(framesFrom(fragmentsOf(stream, random)))
                    .as("trial %d of %d from seed %d, delivered in fragments", trial, SPLIT_TRIALS, SEED)
                    .isEqualTo(expected);
        }
    }

    @Test
    void arbitraryBytesAreAnsweredWithFramesOrOneOfTheThreeTerminalCodesAndWithNothingElse() {
        final Random random = new Random(SEED);

        for (int trial = 1; trial <= ARBITRARY_TRIALS; trial++) {
            final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);
            try {
                for (final byte[] fragment : arbitraryFragments(random)) {
                    if (!channel.isOpen()) {
                        break;
                    }
                    feed(channel, fragment, trial);
                    drain(channel);
                }
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    @Test
    void closingTheConnectionWhileAFrameIsHalfArrivedReleasesTheBytesItWasHolding() {
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);
        final byte[] frame = framed(payloadOf(40));
        final ByteBuf half = Unpooled.wrappedBuffer(frame, 0, 20);

        channel.writeInbound(half);
        assertThat(half.refCnt()).as("the bytes are held while the rest of the frame is awaited").isOne();

        channel.close();

        assertThat(half.refCnt()).isZero();
        channel.finishAndReleaseAll();
    }

    @Test
    void aMaximumOfZeroIsRefusedByTheConstructor() {
        assertThatThrownBy(() -> new FrameDecoder(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("greater than zero");
    }

    @Test
    void aMaximumLargerThanAThreeByteLengthCanNameIsRefusedByTheConstructor() {
        assertThatThrownBy(() -> new FrameDecoder(FrameDecoder.LARGEST_FRAME_LENGTH + 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("above every length a peer can spell");
    }

    @Test
    void aMaximumOfExactlyWhatAThreeByteLengthCanNameIsAccepted() {
        final EmbeddedChannel channel = new EmbeddedChannel(new FrameDecoder(FrameDecoder.LARGEST_FRAME_LENGTH));

        channel.writeInbound(Unpooled.wrappedBuffer(framed(payloadOf(3))));

        assertThat(drain(channel)).containsExactly(hexOf(payloadOf(3)));
        channel.finishAndReleaseAll();
    }

    @Test
    void aReadWhoseCumulationCannotBeGrownClosesTheConnectionAndNothingBehindItIsDelivered() {
        final FailingAllocator allocator = new FailingAllocator();
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);
        channel.config().setAllocator(allocator);
        final byte[] first = framed(payloadOf(10));
        // A buffer with no room to spare, so the second read has to grow it with the channel's
        // allocator.
        channel.writeInbound(Unpooled.wrappedBuffer(first, 0, 3));
        allocator.failNext();

        assertThatThrownBy(() -> channel.writeInbound(Unpooled.wrappedBuffer(first, 3, first.length - 3)))
                .as("the failure is announced as what it was")
                .isInstanceOf(OutOfMemoryError.class);

        assertThat(channel.isOpen())
                .as("a read whose bytes were lost ends the connection instead of reading on")
                .isFalse();
        assertThat(channel.config().isAutoRead()).isFalse();
        assertThat(drain(channel)).isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void bytesArrivingAfterAFailedReadAreNeverTakenAsTheRestOfTheInterruptedFrame() {
        final FailingAllocator allocator = new FailingAllocator();
        final EmbeddedChannel channel = new EmbeddedChannel(new DeferredClose(), new FrameDecoder(MAX_FRAME_LENGTH));
        channel.config().setAllocator(allocator);
        final byte[] first = framed(payloadOf(6));
        channel.writeInbound(Unpooled.wrappedBuffer(first, 0, 3));
        allocator.failNext();
        assertThatThrownBy(() -> channel.writeInbound(Unpooled.wrappedBuffer(first, 3, first.length - 3)))
                .isInstanceOf(OutOfMemoryError.class);

        // The close is deferred, so these arrive at a decoder that has given up on the stream. Read
        // on, the two waiting payload bytes and these would make a six-byte frame the peer never
        // sent.
        channel.writeInbound(Unpooled.wrappedBuffer(framed(payloadOf(3))));
        channel.writeInbound(Unpooled.wrappedBuffer(framed(payloadOf(3))));

        assertThat(drain(channel))
                .as("nothing is delivered once a read has lost bytes")
                .isEmpty();
        channel.finishAndReleaseAll();
    }

    @Test
    void aReadWhoseCompactingCopyCannotBeAllocatedClosesTheConnection() {
        final FailingAllocator allocator = new FailingAllocator();
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);
        channel.config().setAllocator(allocator);
        final byte[] frame = framed(payloadOf(5));
        // One whole frame and the first byte of the next in a buffer far larger than what waits, so
        // the decoder copies the waiting byte into a buffer of its own size after the read.
        final ByteBuf read = Unpooled.buffer(4 * FrameDecoder.SPARE_CAPACITY)
                .writeBytes(frame)
                .writeByte(0x05);
        allocator.failNext();

        assertThatThrownBy(() -> channel.writeInbound(read)).isInstanceOf(OutOfMemoryError.class);

        assertThat(channel.isOpen()).isFalse();
        assertThat(drain(channel))
                .as("the frame that was whole before the failure was delivered, nothing after it")
                .containsExactly(hexOf(payloadOf(5)));
        channel.finishAndReleaseAll();
    }

    private static void feed(final EmbeddedChannel channel, final byte[] fragment, final int trial) {
        final ByteBuf bytes = Unpooled.wrappedBuffer(fragment);
        try {
            channel.writeInbound(bytes);
        } catch (final ProtocolViolationException declared) {
            assertThat(declared.code())
                    .as("trial %d from seed %d: %s", trial, SEED, declared.getMessage())
                    .isIn(TERMINAL_CODES);
        } catch (final RuntimeException undeclared) {
            throw new AssertionError("Arbitrary bytes on trial " + trial + " from seed " + SEED
                    + " produced " + undeclared, undeclared);
        }
    }

    private static EmbeddedChannel channelWith(final int maxFrameLength) {
        return new EmbeddedChannel(new FrameDecoder(maxFrameLength));
    }

    private static List<String> framesFrom(final List<byte[]> fragments) {
        final EmbeddedChannel channel = channelWith(MAX_FRAME_LENGTH);
        final List<String> frames = new ArrayList<>();
        try {
            for (final byte[] fragment : fragments) {
                channel.writeInbound(Unpooled.wrappedBuffer(fragment));
                frames.addAll(drain(channel));
            }
        } finally {
            channel.finishAndReleaseAll();
        }
        return frames;
    }

    private static List<String> drain(final EmbeddedChannel channel) {
        final List<String> frames = new ArrayList<>();
        for (ByteBuf frame = channel.readInbound(); frame != null; frame = channel.readInbound()) {
            try {
                frames.add(hexOf(frame));
            } finally {
                frame.release();
            }
        }
        return frames;
    }

    private static List<byte[]> payloadsFor(final Random random) {
        final List<byte[]> payloads = new ArrayList<>();
        final int frames = 1 + random.nextInt(4);
        for (int frame = 0; frame < frames; frame++) {
            payloads.add(payloadOf(PAYLOAD_LENGTHS[random.nextInt(PAYLOAD_LENGTHS.length)]));
        }
        return payloads;
    }

    private static List<byte[]> fragmentsOf(final byte[] stream, final Random random) {
        final List<byte[]> fragments = new ArrayList<>();
        int start = 0;
        while (start < stream.length) {
            final int size = 1 + random.nextInt(Math.min(64, stream.length - start));
            final byte[] fragment = new byte[size];
            System.arraycopy(stream, start, fragment, 0, size);
            fragments.add(fragment);
            start += size;
        }
        return fragments;
    }

    private static List<byte[]> singleBytesOf(final byte[] stream) {
        final List<byte[]> fragments = new ArrayList<>();
        for (final byte value : stream) {
            fragments.add(new byte[]{value});
        }
        return fragments;
    }

    private static List<byte[]> arbitraryFragments(final Random random) {
        final List<byte[]> fragments = new ArrayList<>();
        final int count = 1 + random.nextInt(6);
        for (int fragment = 0; fragment < count; fragment++) {
            final byte[] bytes = new byte[1 + random.nextInt(24)];
            random.nextBytes(bytes);
            fragments.add(bytes);
        }
        return fragments;
    }

    private static byte[] streamOf(final List<byte[]> payloads) {
        final ByteArrayOutputStream stream = new ByteArrayOutputStream();
        for (final byte[] payload : payloads) {
            stream.writeBytes(framed(payload));
        }
        return stream.toByteArray();
    }

    private static byte[] framed(final byte[] payload) {
        final ByteArrayOutputStream frame = new ByteArrayOutputStream();
        frame.writeBytes(varIntOf(payload.length));
        frame.writeBytes(payload);
        return frame.toByteArray();
    }

    private static byte[] varIntOf(final int value) {
        final ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        int remaining = value;
        while ((remaining & ~0x7F) != 0) {
            encoded.write((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        encoded.write(remaining);
        return encoded.toByteArray();
    }

    private static byte[] payloadOf(final int length) {
        final byte[] payload = new byte[length];
        for (int index = 0; index < length; index++) {
            payload[index] = (byte) (index + 1);
        }
        return payload;
    }

    private static List<String> hexOf(final List<byte[]> payloads) {
        final List<String> rendered = new ArrayList<>();
        for (final byte[] payload : payloads) {
            rendered.add(hexOf(payload));
        }
        return rendered;
    }

    private static String hexOf(final byte[] payload) {
        return HexFormat.of().formatHex(payload);
    }

    private static String hexOf(final ByteBuf frame) {
        final byte[] bytes = new byte[frame.readableBytes()];
        frame.getBytes(frame.readerIndex(), bytes);
        return hexOf(bytes);
    }

    private static final class CountingAllocator extends AbstractByteBufAllocator {

        private int buffers;

        private int largestCapacity;

        private ByteBuf largest;

        private CountingAllocator() {
            super(false);
        }

        @Override
        protected ByteBuf newHeapBuffer(final int initialCapacity, final int maxCapacity) {
            return record(UnpooledByteBufAllocator.DEFAULT.heapBuffer(initialCapacity, maxCapacity));
        }

        @Override
        protected ByteBuf newDirectBuffer(final int initialCapacity, final int maxCapacity) {
            return record(UnpooledByteBufAllocator.DEFAULT.directBuffer(initialCapacity, maxCapacity));
        }

        @Override
        public boolean isDirectBufferPooled() {
            return false;
        }

        private ByteBuf record(final ByteBuf buffer) {
            this.buffers++;
            if (buffer.capacity() > this.largestCapacity) {
                this.largestCapacity = buffer.capacity();
                this.largest = buffer;
            }
            return buffer;
        }

        private int buffers() {
            return this.buffers;
        }

        private int largestCapacity() {
            return this.largestCapacity;
        }

        private ByteBuf largest() {
            return this.largest;
        }
    }

    // Hands out buffers like Netty's unpooled allocator and fails the one allocation it was told to,
    // the way a process whose direct memory has run out fails it.
    private static final class FailingAllocator extends AbstractByteBufAllocator {

        private boolean failNext;

        private FailingAllocator() {
            super(false);
        }

        private void failNext() {
            this.failNext = true;
        }

        @Override
        protected ByteBuf newHeapBuffer(final int initialCapacity, final int maxCapacity) {
            failIfAsked(initialCapacity);
            return UnpooledByteBufAllocator.DEFAULT.heapBuffer(initialCapacity, maxCapacity);
        }

        @Override
        protected ByteBuf newDirectBuffer(final int initialCapacity, final int maxCapacity) {
            failIfAsked(initialCapacity);
            return UnpooledByteBufAllocator.DEFAULT.directBuffer(initialCapacity, maxCapacity);
        }

        @Override
        public boolean isDirectBufferPooled() {
            return false;
        }

        private void failIfAsked(final int capacity) {
            if (this.failNext) {
                this.failNext = false;
                throw new OutOfMemoryError("failed to allocate " + capacity + " byte(s), as this test asked");
            }
        }
    }

    private static final class ViolationWatch extends ChannelInboundHandlerAdapter {

        private static final int NEVER_REPORTED = -1;

        private final CountingAllocator allocator;

        private int buffersWhenReported = NEVER_REPORTED;

        private ViolationWatch(final CountingAllocator allocator) {
            this.allocator = allocator;
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            if (cause instanceof ProtocolViolationException && this.buffersWhenReported == NEVER_REPORTED) {
                this.buffersWhenReported = this.allocator.buffers();
            }
            ctx.fireExceptionCaught(cause);
        }

        private int buffersWhenReported() {
            return this.buffersWhenReported;
        }
    }

    private static final class DeferredClose extends ChannelOutboundHandlerAdapter {

        // Netty's SSL handler defers a close this way while it flushes close_notify and waits out its
        // timeouts, and so does a socket with a positive linger.
        @Override
        public void close(final ChannelHandlerContext ctx, final ChannelPromise promise) {
        }
    }
}
