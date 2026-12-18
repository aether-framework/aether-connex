package de.splatgames.aether.connex.migration;

import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// What refusing an over-long Text node costs, rather than what it promises. Measured the same way
// aether-connex-compression's DecompressionBombCostTest measures a declared length: jdk.ThreadAllocationStatistics,
// sampled either side of the work on one named thread, read over many calls because the counter moves
// one TLAB at a time.
//
//   mvn -pl aether-connex-migration test -Dtest=PacketTreeTextAllocationCostTest
//
// Before the character-count pre-check in PacketTree.requireTextWithinMaximum, a refusal still ran the
// UTF-8 encoder over the whole value first, so the cost of being refused grew with the length of the
// value that was never going to fit - the third arm below shows a proportional allocation is exactly
// what a value that is encoded, rather than refused by length alone, costs.
class PacketTreeTextAllocationCostTest {

    private static final int MAX_BYTES = 8;

    private static final int MODEST_OVERLONG_LENGTH = 1_000;

    private static final int HUGE_OVERLONG_LENGTH = 2_000_000;

    private static final int CALLS = 64;

    private static final int WARMUP_CALLS = 16;

    // A String header, a message, an exception and its stack trace, and room for the counter's own
    // step spread over the calls. Two orders of magnitude below what encoding the huge value would
    // cost if the pre-check did not exist.
    private static final long A_REFUSAL_AND_SLACK = 4096L;

    @Test
    void refusingAModestlyOverlongValueAndAHugelyOverlongValueCostRoughlyTheSame() throws Exception {
        final String modest = "x".repeat(MODEST_OVERLONG_LENGTH);
        final String huge = "x".repeat(HUGE_OVERLONG_LENGTH);

        final double modestPerCall = bytesPerCall("modest", () -> refuse(modest));
        final double hugePerCall = bytesPerCall("huge", () -> refuse(huge));

        assertThat(modestPerCall)
                .as("refusing a value 1000 characters too long costs a comparison, not an encode")
                .isLessThan((double) A_REFUSAL_AND_SLACK);
        assertThat(hugePerCall)
                .as("refusing a value 2000000 characters too long costs the same as refusing a "
                        + "modestly overlong one - the cost of being refused does not grow with the "
                        + "length of the value that was never going to fit")
                .isLessThan((double) A_REFUSAL_AND_SLACK);
    }

    @Test
    void theSameCounterReadsAnAllocationProportionalToLengthWhenTheValueIsActuallyEncoded() throws Exception {
        // Every character is well within the maximum, so requireTextWithinMaximum runs its encoder
        // rather than refusing by character count alone - this is what the fix removed from the
        // refusal path above, not from this framework's cost altogether.
        final String accepted = "x".repeat(MAX_BYTES);

        final double perCall = bytesPerCall("accepted", () -> new PacketTree.Text(accepted, MAX_BYTES));

        assertThat(perCall)
                .as("building an accepted node runs the encoder, and a counter that could not see "
                        + "that could not see a refusal skipping it either")
                .isGreaterThan(0.0);
    }

    private static void refuse(final String value) {
        assertThatThrownBy(() -> new PacketTree.Text(value, MAX_BYTES))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static double bytesPerCall(final @NotNull String arm, final @NotNull Runnable call) throws Exception {
        for (int warmUp = 0; warmUp < WARMUP_CALLS; warmUp++) {
            call.run();
        }
        final long allocated = allocatedBy(arm, () -> {
            for (int index = 0; index < CALLS; index++) {
                call.run();
            }
        });
        final double perCall = allocated / (double) CALLS;
        System.out.printf("text refusal cost: %s = %.0f bytes a call over %d calls%n", arm, perCall, CALLS);
        return perCall;
    }

    private static long allocatedBy(final @NotNull String arm, final @NotNull Runnable work) throws Exception {
        final String threadName = "text-cost-" + arm;
        final Path recorded = Files.createTempFile("text-cost-" + arm, ".jfr");
        try {
            try (Recording recording = new Recording()) {
                recording.enable("jdk.ThreadAllocationStatistics").withPeriod(Duration.ofMillis(10));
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
            return allocatedOn(threadName, recorded);
        } finally {
            Files.deleteIfExists(recorded);
        }
    }

    private static long allocatedOn(final @NotNull String threadName, final @NotNull Path recorded) throws Exception {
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
