package de.splatgames.aether.connex.core.internal;

import com.code_intelligence.jazzer.api.FuzzedDataProvider;
import com.code_intelligence.jazzer.junit.FuzzTest;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.AbstractByteBufAllocator;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * Arbitrary bytes, cut into reads of arbitrary sizes and delivered in read buffers with arbitrary
 * room to spare.
 *
 * <p>Whatever the cut, the decoder delivers the frames the same bytes give in one read, refuses with
 * one of its three terminal codes or not at all, and after every read keeps a buffer of at most twice
 * the bytes that wait plus {@link FrameDecoder#SPARE_CAPACITY}. After every read the count of frames
 * in the read is the number of frames that read delivered, or, for a read that delivered none, the
 * count of the read before it, and the decoder no longer says it is delivering a read.
 *
 * <p>And whichever allocation of the channel's allocator fails, the frames delivered are the first
 * frames the same bytes give without the failure, and none is delivered once the failure has been
 * announced: a read that lost bytes ends the connection instead of reading on.
 *
 * <p>Without {@code JAZZER_FUZZ} this replays the committed inputs under
 * {@code src/test/resources/.../FrameDecoderFuzzTestInputs/<method>/}.
 */
class FrameDecoderFuzzTest {

    private static final Set<DiagnosticCode> TERMINAL_CODES = Set.of(
            Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG,
            Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL,
            Diagnostics.FRAME_LENGTH_EXCEEDS_LIMIT);

    @FuzzTest(maxDuration = "30s")
    void anyCutOfAnyBytesDecodesAsOneReadDoesAndKeepsABufferOfTheWaitingBytesSize(
            final @NotNull FuzzedDataProvider data) {
        final int limit = data.consumeInt(1, 4096);
        final int reads = data.consumeInt(1, 16);
        final int[] lengths = new int[reads];
        final int[] spare = new int[reads];
        for (int read = 0; read < reads; read++) {
            lengths[read] = data.consumeInt(1, 4096);
            spare[read] = data.consumeInt(0, 16_384);
        }
        final byte[] stream = data.consumeRemainingAsBytes();

        final Outcome whole = decode(limit, stream, new int[]{Math.max(1, stream.length)}, new int[]{0});
        final Outcome cut = decode(limit, stream, lengths, spare);

        if (!whole.equals(cut)) {
            throw new AssertionError("limit " + limit + ": one read gave " + whole + ", the cut gave " + cut
                    + " for " + HexFormat.of().formatHex(stream));
        }
    }

    @FuzzTest(maxDuration = "30s")
    void aFailedAllocationEndsTheConnectionAndNoFrameAfterItDiffersFromTheStream(
            final @NotNull FuzzedDataProvider data) {
        final int limit = data.consumeInt(1, 4096);
        final int failAt = data.consumeInt(0, 32);
        final int reads = data.consumeInt(1, 16);
        final int[] lengths = new int[reads];
        final int[] spare = new int[reads];
        for (int read = 0; read < reads; read++) {
            lengths[read] = data.consumeInt(1, 4096);
            spare[read] = data.consumeInt(0, 512);
        }
        final byte[] stream = data.consumeRemainingAsBytes();

        final Outcome whole = decode(limit, stream, new int[]{Math.max(1, stream.length)}, new int[]{0});
        final FailingAllocator allocator = new FailingAllocator(failAt);
        final FrameDecoder decoder = new FrameDecoder(limit);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        channel.config().setAllocator(allocator);
        final List<String> frames = new ArrayList<>();
        boolean failed = false;
        try {
            int start = 0;
            int read = 0;
            while (start < stream.length) {
                final int index = Math.min(read, lengths.length - 1);
                final int length = Math.min(lengths[index], stream.length - start);
                final ByteBuf bytes = Unpooled.buffer(length + spare[index], length + spare[index])
                        .writeBytes(stream, start, length);
                if (!channel.isOpen()) {
                    bytes.release();
                    break;
                }
                try {
                    channel.writeInbound(bytes);
                } catch (final ProtocolViolationException violation) {
                    if (!TERMINAL_CODES.contains(violation.code())) {
                        throw new AssertionError("a read raised " + violation.code(), violation);
                    }
                } catch (final OutOfMemoryError announced) {
                    failed = true;
                }
                drainInto(channel, frames);
                if (failed && channel.isOpen()) {
                    throw new AssertionError("the connection stayed open after a failed read");
                }
                start += length;
                read++;
            }
        } finally {
            channel.finishAndReleaseAll();
        }
        if (frames.size() > whole.frames().size() || !whole.frames().subList(0, frames.size()).equals(frames)) {
            throw new AssertionError("limit " + limit + ", allocation " + failAt + " failing: delivered " + frames
                    + " where the stream gives " + whole.frames() + " for " + HexFormat.of().formatHex(stream));
        }
    }

    /**
     * Feeds the stream in reads of the given lengths, the last one repeated until the stream ends.
     */
    private static @NotNull Outcome decode(final int limit, final byte @NotNull [] stream,
                                           final int @NotNull [] lengths, final int @NotNull [] spare) {
        final FrameDecoder decoder = new FrameDecoder(limit);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final List<String> frames = new ArrayList<>();
        DiagnosticCode refusal = null;
        int expectedCount = 0;
        try {
            int start = 0;
            int read = 0;
            while (start < stream.length && channel.isOpen()) {
                final int index = Math.min(read, lengths.length - 1);
                final int length = Math.min(lengths[index], stream.length - start);
                final ByteBuf bytes = Unpooled.buffer(length + spare[index]).writeBytes(stream, start, length);
                try {
                    channel.writeInbound(bytes);
                } catch (final ProtocolViolationException violation) {
                    if (!TERMINAL_CODES.contains(violation.code())) {
                        throw new AssertionError("a read raised " + violation.code(), violation);
                    }
                    refusal = violation.code();
                }
                final int before = frames.size();
                drainInto(channel, frames);
                final int delivered = frames.size() - before;
                if (delivered > 0) {
                    expectedCount = delivered;
                }
                if (decoder.framesInTheRead() != expectedCount) {
                    throw new AssertionError("a read delivered " + delivered + " frame(s) and the count says "
                            + decoder.framesInTheRead() + ", expected " + expectedCount);
                }
                if (decoder.isDeliveringARead()) {
                    throw new AssertionError("the decoder says it is delivering a read after the read ended");
                }
                final int waiting = decoder.cumulatedBytes();
                if (decoder.cumulationCapacity() > 2 * waiting + FrameDecoder.SPARE_CAPACITY) {
                    throw new AssertionError(decoder.cumulationCapacity() + " bytes kept for " + waiting
                            + " waiting bytes");
                }
                start += length;
                read++;
            }
        } finally {
            channel.finishAndReleaseAll();
        }
        return new Outcome(frames, refusal);
    }

    private static void drainInto(final @NotNull EmbeddedChannel channel, final @NotNull List<String> frames) {
        for (ByteBuf frame = channel.readInbound(); frame != null; frame = channel.readInbound()) {
            try {
                final byte[] bytes = new byte[frame.readableBytes()];
                frame.getBytes(frame.readerIndex(), bytes);
                frames.add(HexFormat.of().formatHex(bytes));
            } finally {
                frame.release();
            }
        }
    }

    /**
     * Hands out unpooled heap buffers and fails the allocation with the given number, counted from
     * zero, as a process whose memory has run out fails it.
     */
    private static final class FailingAllocator extends AbstractByteBufAllocator {

        private final int failAt;

        private int allocations;

        private FailingAllocator(final int failAt) {
            super(false);
            this.failAt = failAt;
        }

        @Override
        protected ByteBuf newHeapBuffer(final int initialCapacity, final int maxCapacity) {
            count();
            return UnpooledByteBufAllocator.DEFAULT.heapBuffer(initialCapacity, maxCapacity);
        }

        @Override
        protected ByteBuf newDirectBuffer(final int initialCapacity, final int maxCapacity) {
            count();
            return UnpooledByteBufAllocator.DEFAULT.directBuffer(initialCapacity, maxCapacity);
        }

        @Override
        public boolean isDirectBufferPooled() {
            return false;
        }

        private void count() {
            if (this.allocations++ == this.failAt) {
                throw new OutOfMemoryError("allocation " + this.failAt + " failed, as this test asked");
            }
        }
    }

    private record Outcome(@NotNull List<String> frames, DiagnosticCode refusal) {
    }
}
