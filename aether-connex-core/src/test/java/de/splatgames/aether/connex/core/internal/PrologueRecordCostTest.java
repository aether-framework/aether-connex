package de.splatgames.aether.connex.core.internal;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import de.splatgames.aether.connex.core.internal.jfr.CostRecordingSupport;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

// What a frame costs a connection that is recording its prologue. The digest's own state is bought
// once, at construction, and the row this test discharges asks that a frame cost nothing beyond it -
// which is a claim about the view a buffer is read through, not about the hashing, and it is exactly
// the kind of claim that is true until somebody reaches for nioBuffer() instead of
// internalNioBuffer().
//
// Measured with jdk.ThreadAllocationStatistics on one named thread, the instrument
// FrameDecoderUnderrunCostTest and PacketBufferViewCostTest already use, with the counter sampled
// either side of the work. Heap buffers on purpose, for the reason that test states: at PARANOID the
// leak detector's own records cost more per call than anything this is looking for.
//
//   mvn -pl aether-connex-core -am test -Dtest=PrologueRecordCostTest
//
class PrologueRecordCostTest {

    private static final int FRAMES = 2_000_000;

    private static final int WARMUP_FRAMES = 400_000;

    private static final int PAYLOAD_LENGTH = 64;

    // The same ceiling FrameDecoderUnderrunCostTest allows, and for the same reason: a view has been
    // read at sixteen bytes on a JVM that had run other classes first, and whether this path costs
    // one or none is not this test's to decide. Do not tighten it to catch a smaller regression in
    // exchange for a flakier build.
    private static final double A_VIEW_AND_SLACK = 32.0d;

    static long guard;

    @Test
    void addingAFrameCostsNothingBeyondTheDigestsOwnState() throws Exception {
        final PrologueRecord record = PrologueRecord.recording();
        final ByteBuf payload = Unpooled.buffer(PAYLOAD_LENGTH).writeZero(PAYLOAD_LENGTH);
        try {
            for (int frame = 0; frame < WARMUP_FRAMES; frame++) {
                record.add(payload);
            }

            final double perFrame = bytesPerFrame("recording", () -> {
                for (int frame = 0; frame < FRAMES; frame++) {
                    record.add(payload);
                }
                guard++;
            });

            assertThat(payload.readableBytes())
                    .as("the anchor: a record that read nothing would also allocate nothing, so what "
                            + "distinguishes a working one from an empty method is that the frame is "
                            + "still whole afterwards and the digest below is not the digest of "
                            + "nothing")
                    .isEqualTo(PAYLOAD_LENGTH);
            assertThat(record.freeze())
                    .as("and that it actually hashed something")
                    .isNotEmpty();
            assertThat(perFrame)
                    .as("a frame costs the digest's own work and the view it is read through; "
                            + "nioBuffer() in place of internalNioBuffer() would put an object here "
                            + "on the path every frame of every recording connection takes")
                    .isLessThanOrEqualTo(A_VIEW_AND_SLACK);
        } finally {
            payload.release();
        }
    }

    @Test
    void aDisabledRecordCostsNothingAtAllPerFrame() throws Exception {
        final PrologueRecord record = PrologueRecord.disabled();
        final ByteBuf payload = Unpooled.buffer(PAYLOAD_LENGTH).writeZero(PAYLOAD_LENGTH);
        try {
            for (int frame = 0; frame < WARMUP_FRAMES; frame++) {
                record.add(payload);
            }

            final double perFrame = bytesPerFrame("disabled", () -> {
                for (int frame = 0; frame < FRAMES; frame++) {
                    record.add(payload);
                }
                guard++;
            });

            assertThat(record.isRecording())
                    .as("the anchor for this arm: it has to actually be the disabled record")
                    .isFalse();
            assertThat(perFrame)
                    .as("the great majority of connections never encrypt anything, and what they "
                            + "pay for this feature is one field and one branch")
                    .isLessThanOrEqualTo(A_VIEW_AND_SLACK);
        } finally {
            payload.release();
        }
    }

    private static double bytesPerFrame(final @NotNull String arm, final @NotNull Runnable work)
            throws Exception {
        final String threadName = "prologue-cost-" + arm;
        final Path recorded = Files.createTempFile("prologue-cost-" + arm, ".jfr");
        try {
            try (Recording recording = CostRecordingSupport.newAllocationCounter()) {
                recording.start();
                final Thread worker = new Thread(() -> {
                    settle();
                    work.run();
                    settle();
                }, threadName);
                worker.start();
                worker.join();
                recording.stop();
                recording.dump(recorded);
            }
            return allocatedBy(threadName, recorded) / (double) FRAMES;
        } finally {
            Files.deleteIfExists(recorded);
        }
    }

    // The counter is sampled periodically rather than on demand, so the work has to sit between two
    // samples of this thread rather than straddle one.
    private static void settle() {
        try {
            Thread.sleep(1200L);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static long allocatedBy(final @NotNull String threadName, final @NotNull Path recorded)
            throws Exception {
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
                .as("the counter has to have been sampled on both sides of the work, or the figure "
                        + "below is a subtraction of one reading from itself")
                .isGreaterThanOrEqualTo(2);
        return highest - lowest;
    }
}
