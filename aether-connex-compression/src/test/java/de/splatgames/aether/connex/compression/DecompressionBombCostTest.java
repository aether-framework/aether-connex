package de.splatgames.aether.connex.compression;

import com.github.luben.zstd.ZstdCompressCtx;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.InstanceOfAssertFactories.throwable;

// What a frame's declared length costs, rather than what it promises. Measured with
// jdk.ThreadAllocationStatistics, the instrument aether-connex-api's PacketBufferViewCostTest built
// and aether-connex-core's FrameDecoderUnderrunCostTest reused, on one named thread with the counter
// sampled either side of the work. The number this test bounds is a per-call ceiling rather than a
// near-zero average, because a decompression legitimately allocates a destination - but it is still
// read over many calls, because the counter moves one TLAB at a time and a TLAB here is about
// thirty-two kilobytes, which is eight times the destination the first arm is asked to prove.
//
//   mvn -pl aether-connex-compression test -Dtest=DecompressionBombCostTest
//
//   declared 4096, payload holds 67108864        6483 bytes a call, refused with AC3001
//   declared 2097151, ceiling 65536              1561 bytes a call, refused with AC3000
//   declared 1048576, payload holds 1048576   1048705 bytes a call, accepted
//
// The third arm is what makes the first two mean anything: the same counter reads a megabyte a call
// when a megabyte a call is genuinely allocated, so the first arm's six kilobytes are a measurement
// of an allocation that did not happen rather than of an instrument that sees nothing.
//
// Heap arrays throughout: the destination this stage allocates is a byte array, which is what this
// counter sees, and at PARANOID a leak-aware buffer would cost more than the object being looked for.
// What it does not see is native memory, which is where the compression library keeps its own working
// state - bounded by the destination it is given, and by nothing in this test.
class DecompressionBombCostTest {

    private static final int THRESHOLD = 64;

    private static final int CEILING = 64 * 1024;

    private static final int BOMB_LENGTH = 64 * 1024 * 1024;

    private static final int DECLARED_BY_THE_BOMB = 4096;

    private static final int ACCEPTED_LENGTH = 1024 * 1024;

    private static final int CALLS = 64;

    private static final int WARMUP_CALLS = 16;

    // A destination of the declared length, an exception, its message and its stack trace, and room
    // for the counter's own step spread over the calls. Chosen to be safe rather than tight: the
    // readings above are 6483 and 1561 bytes a call, so this is nearly twice the larger of them - and
    // four orders of magnitude below what a call would cost if a payload's own idea of its size
    // decided the destination.
    private static final long A_DESTINATION_AND_SLACK = DECLARED_BY_THE_BOMB + 8192L;

    private static byte[] bomb;

    private static byte[] honest;

    @BeforeAll
    static void compressTheFixtures() {
        try (ZstdCompressCtx compressor = new ZstdCompressCtx()) {
            // Without the content size in its header the payload cannot be refused by arithmetic on
            // that header: the library has to decode until the destination is full, which is the
            // adversarial case and the only one that proves the destination is the bound.
            compressor.setLevel(3).setContentSize(false);
            bomb = compressor.compress(repeating(BOMB_LENGTH));
        }
        try (ZstdCompressCtx compressor = new ZstdCompressCtx()) {
            compressor.setLevel(3);
            honest = compressor.compress(repeating(ACCEPTED_LENGTH));
        }
    }

    @Test
    void aBombIsRefusedHavingAllocatedTheLengthItDeclaredRatherThanTheLengthItHolds() throws Exception {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final Throwable[] refusal = new Throwable[1];

        final double perCall = bytesPerCall("bomb", stage, DECLARED_BY_THE_BOMB, bomb,
                (subject, frame) -> refusal[0] = catchThrowable(() -> subject.decompress(frame)));

        assertThat(refusal[0])
                .as("a payload that outgrows the length it declared is the mismatch, not a new failure")
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.DECOMPRESSED_LENGTH_MISMATCH);
        assertThat(perCall)
                .as("the payload decompresses to " + BOMB_LENGTH + " bytes and the frame declared "
                        + DECLARED_BY_THE_BOMB + "; what a bomb costs is the number that was checked")
                .isLessThan((double) A_DESTINATION_AND_SLACK);
    }

    @Test
    void aFrameDeclaringMoreThanTheCeilingIsRefusedBeforeAnythingIsAllocatedFromWhatItDeclared() throws Exception {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final int aboveTheCeiling = CompressionStage.LARGEST_UNCOMPRESSED_LENGTH;
        final Throwable[] refusal = new Throwable[1];

        final double perCall = bytesPerCall("ceiling", stage, aboveTheCeiling, bomb,
                (subject, frame) -> refusal[0] = catchThrowable(() -> subject.decompress(frame)));

        assertThat(refusal[0])
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.UNCOMPRESSED_LENGTH_EXCEEDS_LIMIT);
        assertThat(perCall)
                .as("a frame declaring " + aboveTheCeiling + " bytes is refused before a destination "
                        + "of that size exists, so nothing near that number is ever allocated")
                .isLessThan((double) A_DESTINATION_AND_SLACK);
    }

    @Test
    void aDeclaredLengthWithNoPayloadBehindItIsRefusedWithoutAllocatingTheDeclaredLength() throws Exception {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CEILING);
        final Throwable[] refusal = new Throwable[1];

        // The declared length is the ceiling itself: if this were allocated, it would cost as much as
        // the third arm below, which is what "aBombIsRefused..." already shows this counter can see.
        final double perCall = bytesPerCall("empty-payload", stage, CEILING, new byte[0],
                (subject, frame) -> refusal[0] = catchThrowable(() -> subject.decompress(frame)));

        assertThat(refusal[0])
                .as("a declared length with nothing behind it is not something to decompress")
                .isInstanceOf(ProtocolViolationException.class)
                .asInstanceOf(throwable(ProtocolViolationException.class))
                .extracting(ProtocolViolationException::code)
                .isEqualTo(Diagnostics.COMPRESSED_PAYLOAD_MALFORMED);
        assertThat(perCall)
                .as("a three-byte frame with no payload behind it costs one comparison, not an "
                        + "allocation of the " + CEILING + " bytes it declared")
                .isLessThan((double) A_DESTINATION_AND_SLACK);
    }

    @Test
    void theSameCounterReadsAMegabyteACallWhenAMegabyteACallIsGenuinelyAllocated() throws Exception {
        final CompressionStage stage = new CompressionStage(THRESHOLD, CompressionStage.LARGEST_UNCOMPRESSED_LENGTH);

        final double perCall = bytesPerCall("accepted", stage, ACCEPTED_LENGTH, honest,
                (subject, frame) -> subject.decompress(frame).release());

        assertThat(perCall)
                .as("an accepted decompression allocates its destination, and a counter that could "
                        + "not see that could not see a bomb allocating one either")
                .isGreaterThanOrEqualTo(ACCEPTED_LENGTH);
    }

    private static @NotNull ByteBuf frame(final int declaredLength, final byte @NotNull [] payload) {
        final ByteBuf frame = Unpooled.buffer(3 + payload.length);
        PacketBuffer.wrapping(frame).writeVarInt(declaredLength);
        return frame.writeBytes(payload);
    }

    private static byte[] repeating(final int length) {
        final byte[] plaintext = new byte[length];
        for (int index = 0; index < length; index++) {
            plaintext[index] = (byte) ('a' + index % 7);
        }
        return plaintext;
    }

    private static double bytesPerCall(final @NotNull String arm,
                                       final @NotNull CompressionStage stage,
                                       final int declaredLength,
                                       final byte @NotNull [] payload,
                                       final @NotNull Call call) throws Exception {
        for (int warmUp = 0; warmUp < WARMUP_CALLS; warmUp++) {
            call.run(stage, frame(declaredLength, payload));
        }
        // Every frame the measured calls consume is built before the counter is read, so what the
        // reading holds is the decompression and not the bytes a peer had already sent.
        final ByteBuf[] frames = new ByteBuf[CALLS];
        for (int index = 0; index < CALLS; index++) {
            frames[index] = frame(declaredLength, payload);
        }

        final long allocated = allocatedBy(arm, () -> {
            for (final ByteBuf frame : frames) {
                call.run(stage, frame);
            }
        });
        final double perCall = allocated / (double) CALLS;
        System.out.printf("bomb cost: %s = %.0f bytes a call over %d calls%n", arm, perCall, CALLS);
        return perCall;
    }

    private static long allocatedBy(final @NotNull String arm, final @NotNull Runnable work) throws Exception {
        final String threadName = "bomb-cost-" + arm;
        final Path recorded = Files.createTempFile("bomb-cost-" + arm, ".jfr");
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

    private interface Call {

        void run(CompressionStage stage, ByteBuf frame);
    }
}
