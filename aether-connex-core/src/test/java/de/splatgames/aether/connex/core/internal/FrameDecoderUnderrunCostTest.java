package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.core.internal.jfr.CostRecordingSupport;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// What a peer buys with one byte. A peer that sends one byte per read drives exactly one decode per
// byte, and both fixtures here are shaped so that a decode which waits leaves them as it found them
// - so one call is one byte sent, and the allocation divided by the calls is the allocation divided
// by the bytes. Measured with jdk.ThreadAllocationStatistics, the instrument aether-connex-api's
// PacketBufferViewCostTest built, on one named thread with the counter sampled either side of the
// work. Heap buffers on purpose: at PARANOID the leak detector's own records cost more per decode
// than anything this test is looking for.
//
//   mvn -pl aether-connex-core -am test -Dtest=FrameDecoderUnderrunCostTest
//
//                      before     after
//   partial prefix     1384.02     0.02   bytes a byte sent
//   partial payload       0.02     0.02   bytes a byte sent
//
// The 1384 was one exception, its message and its stack trace, per byte the peer sent. What is left
// is the view, and whether it costs sixteen bytes or nothing is not this test's to decide: 16.02 has
// been read on the prefix arm in a JVM that had run other test classes first, which is the whole of
// what aether-connex-api's PacketBufferViewCostTest measures. That is why the ceiling below allows a
// view and why it is asserted instead of the zero.
class FrameDecoderUnderrunCostTest {

    private static final int BYTES_SENT = 2_000_000;

    private static final int WARMUP_BYTES = 400_000;

    private static final int SEGMENT_LENGTH = 1400;

    // A view is sixteen bytes, and whether C2 removes it is not this decoder's to choose. Anything
    // above this is a second object per byte, which is what an exception on the waiting path was.
    // Chosen to be safe rather than tight: the measurement this ceiling gates has read 16.0168 in
    // the ordering mvn verify actually produces, so this is one whole extra sixteen-byte object of
    // headroom, not a number worked backward from that reading. It catches the regression it was
    // built for - the exception path this unit removed cost about 1400 bytes a byte sent, four
    // orders of magnitude above this ceiling - but it will not catch a second per-byte object that
    // costs sixteen bytes or fewer arriving on this path later. Do not tighten it to make the build
    // flakier in exchange for catching a smaller regression; that trade is not this test's to make.
    private static final double A_VIEW_AND_SLACK = 32.0d;

    static long guard;

    @Test
    void aLengthPrefixTrickledOneByteAtATimeCostsNoMoreThanTheViewItIsReadThrough() throws Exception {
        final FrameDecoder decoder = new FrameDecoder(FrameDecoder.LARGEST_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        // One byte of a length prefix that says another byte follows: the whole of what a trickling
        // peer has sent, and every decode of it waits and restores what it read.
        final ByteBuf arrived = Unpooled.buffer(8).writeByte(0x80);
        final int sentBytes = arrived.readableBytes();
        final List<Object> frames = new ArrayList<>();
        try {
            warmUp(() -> decoder.decode(context, arrived, frames));

            final double perByte = bytesPerByteSent("partial-prefix",
                    () -> repeat(() -> decoder.decode(context, arrived, frames)));

            assertThat(frames).as("a prefix that has not arrived delivers nothing").isEmpty();
            // The anchor: an empty decode() would also leave frames empty and cost nothing, so
            // neither assertion above tells "waited" from "did nothing at all" apart. A decode that
            // actually ran the read leaves the reader index and the readable-byte count exactly
            // where a real wait leaves them - which a no-op leaves alone too, but for a different
            // reason, so this is read together with aCompleteFrameArrivingWholeIsActuallyDelivered
            // rather than in place of it.
            assertThat(arrived.readerIndex())
                    .as("waiting for the rest of a length prefix never advances the reader index")
                    .isZero();
            assertThat(arrived.readableBytes())
                    .as("waiting for the rest of a length prefix never consumes what has arrived")
                    .isEqualTo(sentBytes);
            assertThat(perByte)
                    .as("waiting for the rest of a length prefix is the ordinary case and costs no object of its own")
                    .isLessThanOrEqualTo(A_VIEW_AND_SLACK);
        } finally {
            arrived.release();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aPayloadArrivingOneByteAtATimeCostsNoMoreThanTheViewItsPrefixIsReadThrough() throws Exception {
        final FrameDecoder decoder = new FrameDecoder(FrameDecoder.LARGEST_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        // A complete prefix declaring the largest frame the format can name, and one segment of it:
        // every decode reads the prefix, finds the payload short and restores what it read.
        final ByteBuf arrived = Unpooled.buffer(SEGMENT_LENGTH + 8)
                .writeByte(0xFF).writeByte(0xFF).writeByte(0x7F)
                .writeZero(SEGMENT_LENGTH);
        final int sentBytes = arrived.readableBytes();
        final List<Object> frames = new ArrayList<>();
        try {
            warmUp(() -> decoder.decode(context, arrived, frames));

            final double perByte = bytesPerByteSent("partial-payload",
                    () -> repeat(() -> decoder.decode(context, arrived, frames)));

            assertThat(frames).as("a payload that has not arrived delivers nothing").isEmpty();
            // See the sibling assertion in aLengthPrefixTrickledOneByteAtATimeCostsNoMoreThanTheViewItIsReadThrough
            // for why this anchor is needed alongside the empty-frames assertion above.
            assertThat(arrived.readerIndex())
                    .as("a payload that has not arrived never advances the reader index")
                    .isZero();
            assertThat(arrived.readableBytes())
                    .as("a payload that has not arrived never consumes what has arrived")
                    .isEqualTo(sentBytes);
            assertThat(perByte)
                    .as("this branch never threw, and the change to the one that did must not have given it a cost")
                    .isLessThanOrEqualTo(A_VIEW_AND_SLACK);
        } finally {
            arrived.release();
            channel.finishAndReleaseAll();
        }
    }

    @Test
    void aCompleteFrameArrivingWholeIsActuallyDelivered() {
        // Neither arm above can tell "decode() waited" from "decode() was emptied out": both are
        // shaped to never deliver anything, so both stay green either way. This is the arm that
        // cannot: a frame that has arrived in full must be delivered and its bytes consumed, which a
        // no-op decode() never does.
        final FrameDecoder decoder = new FrameDecoder(FrameDecoder.LARGEST_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel(decoder);
        final ChannelHandlerContext context = channel.pipeline().context(decoder);
        final ByteBuf arrived = Unpooled.buffer(8).writeByte(0x01).writeByte(0x2A);
        final List<Object> frames = new ArrayList<>();
        try {
            decoder.decode(context, arrived, frames);

            assertThat(frames).as("a frame that has arrived whole is delivered").hasSize(1);
            assertThat(arrived.readableBytes()).as("the frame's bytes, prefix included, are consumed").isZero();
        } finally {
            for (final Object frame : frames) {
                ((ByteBuf) frame).release();
            }
            arrived.release();
            channel.finishAndReleaseAll();
        }
    }

    private static void warmUp(final @NotNull Runnable work) {
        for (int sent = 0; sent < WARMUP_BYTES; sent++) {
            work.run();
        }
    }

    private static void repeat(final @NotNull Runnable work) {
        for (int sent = 0; sent < BYTES_SENT; sent++) {
            work.run();
        }
        guard++;
    }

    private static double bytesPerByteSent(final @NotNull String arm, final @NotNull Runnable work) throws Exception {
        final String threadName = "underrun-cost-" + arm;
        final Path recorded = Files.createTempFile("underrun-cost-" + arm, ".jfr");
        try {
            try (Recording recording = CostRecordingSupport.newAllocationCounter()) {
                recording.start();
                final Thread worker = new Thread(() -> {
                    sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                    work.run();
                    sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                }, threadName);
                worker.start();
                worker.join();
                recording.stop();
                recording.dump(recorded);
            }
            final double perByte = allocatedBy(threadName, recorded) / (double) BYTES_SENT;
            System.out.printf("underrun cost: %s = %.4f bytes a byte sent over %d bytes%n",
                    arm, perByte, BYTES_SENT);
            return perByte;
        } finally {
            Files.deleteIfExists(recorded);
        }
    }

    private static long allocatedBy(final @NotNull String threadName, final @NotNull Path recorded) throws Exception {
        long lowest = Long.MAX_VALUE;
        long highest = Long.MIN_VALUE;
        int samples = 0;
        try (RecordingFile file = new RecordingFile(recorded)) {
            while (file.hasMoreEvents()) {
                final RecordedEvent event = file.readEvent();
                if (event.getThread("thread") == null
                        || !threadName.equals(event.getThread("thread").getJavaName())) {
                    continue;
                }
                final long allocated = event.getLong("allocated");
                lowest = Math.min(lowest, allocated);
                highest = Math.max(highest, allocated);
                samples++;
            }
        }
        assertThat(samples)
                .as("the counter has to be sampled on both sides of the work for the delta to mean anything")
                .isGreaterThan(1);
        return highest - lowest;
    }

    private static void sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork() {
        try {
            Thread.sleep(500);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The measurement thread was interrupted.", interrupted);
        }
    }
}
