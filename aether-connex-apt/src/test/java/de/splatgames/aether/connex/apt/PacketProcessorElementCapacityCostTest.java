package de.splatgames.aether.connex.apt;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static de.splatgames.aether.connex.apt.ProcessorHarness.Compilation;
import static de.splatgames.aether.connex.apt.ProcessorHarness.compile;
import static de.splatgames.aether.connex.apt.ProcessorHarness.packet;
import static org.assertj.core.api.Assertions.assertThat;

// What a generated repeated read's declared count costs, rather than what it promises. Measured with
// jdk.ThreadAllocationStatistics, the instrument aether-connex-api's PacketBufferViewCostTest built
// and aether-connex-compression's DecompressionBombCostTest reused for exactly this shape of claim: a
// length-bearing count driving an allocation before anything behind it has been checked.
//
//   mvn -pl aether-connex-apt test -Dtest=PacketProcessorElementCapacityCostTest
//
// A three-byte frame declaring 2,000,000 elements and holding nothing behind them, decoded by
// new ArrayList<>(ids$count) before this fix, measured 8,843,872 bytes allocated for that one call -
// the count alone, at four bytes a compressed reference. The same frame decoded by
// new ArrayList<>(Math.min(ids$count, $buffer.readableBytes())) measures under a hundredth of that,
// because readableBytes() is zero once the three-byte count itself has been consumed.
class PacketProcessorElementCapacityCostTest {

    private static final int DECLARED_COUNT = 2_000_000;

    private static final int CALLS = 8;

    private static final int WARMUP_CALLS = 2;

    // Two orders of magnitude below what the count alone would allocate (roughly eight million
    // bytes), and comfortably above what a handful of small objects - the exception, its message, the
    // stack trace an underrun throws - could plausibly cost.
    private static final long UNDER_WHAT_THE_UNCAPPED_COUNT_WOULD_ALLOCATE = 262_144L;

    @Test
    void aThreeByteFrameClaimingTheCeilingDoesNotAllocateForTheCountItWroteDown(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work,
                packet("@Element(maxElements = " + DECLARED_COUNT + ", of = Wire.Encoding.VAR_INT) "
                        + "List<Integer> ids"));
        assertThat(compilation.succeeded()).isTrue();

        try (URLClassLoader loader = new URLClassLoader(
                new URL[]{compilation.classes().toUri().toURL()}, getClass().getClassLoader())) {
            final Class<?> codecType = loader.loadClass("probe.ProbeCodec");
            final Codec<?> codec = (Codec<?>) codecType.getMethod("codec").invoke(null);

            final double perCall = bytesPerCall(() -> {
                final ByteBuf bytes = Unpooled.buffer(3);
                try {
                    PacketBuffer.wrapping(bytes).writeVarInt(DECLARED_COUNT);
                    try {
                        codec.decode(PacketBuffer.wrapping(bytes));
                    } catch (final ProtocolViolationException underrun) {
                        // Expected: the count claims two million elements and three bytes hold none
                        // of them. What this test measures is what happened before this was thrown.
                    }
                } finally {
                    bytes.release();
                }
            });

            assertThat(perCall)
                    .as("a declared count of " + DECLARED_COUNT + " over a three-byte frame with "
                            + "nothing behind it must not allocate anywhere near what the count alone "
                            + "would - 8,843,872 bytes is what the same declaration measured before "
                            + "this fix")
                    .isLessThan((double) UNDER_WHAT_THE_UNCAPPED_COUNT_WOULD_ALLOCATE);
        }
    }

    private static double bytesPerCall(final @NotNull Runnable call) throws Exception {
        for (int warmUp = 0; warmUp < WARMUP_CALLS; warmUp++) {
            call.run();
        }
        final long allocated = allocatedBy(call);
        final double perCall = allocated / (double) CALLS;
        System.out.printf("element capacity cost: %.0f bytes a call over %d calls%n", perCall, CALLS);
        return perCall;
    }

    private static long allocatedBy(final @NotNull Runnable call) throws Exception {
        final String threadName = "element-capacity-cost";
        final Path recorded = Files.createTempFile("element-capacity-cost", ".jfr");
        try {
            try (Recording recording = new Recording()) {
                recording.enable("jdk.ThreadAllocationStatistics").withPeriod(Duration.ofMillis(10));
                recording.start();
                final Thread worker = new Thread(() -> {
                    sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                    for (int index = 0; index < CALLS; index++) {
                        call.run();
                    }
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

    private static long allocatedOn(final @NotNull String threadName, final @NotNull Path recorded)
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
                .as("the counter has to be sampled on both sides of the work for the delta to mean "
                        + "anything")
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
