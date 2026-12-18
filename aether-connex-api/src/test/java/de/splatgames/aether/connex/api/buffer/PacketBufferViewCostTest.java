package de.splatgames.aether.connex.api.buffer;

import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

// A view is sixteen bytes. The escaping arm always pays them; a confined arm - the shape
// FrameDecoder is in - pays them or pays nothing, and which one depends on whether C2 inlined
// PacketBuffer's VarInt read into the decode. That is why a ceiling is asserted and not the zero.
// Both class orderings below were re-measured, three runs out of three each, and neither moves the
// readVarInt() arm: it reads 0.0150 bytes a call whether this class runs alone or after
// PacketBufferTest.
// A class ordering is not what flips this arm between the two states; -XX:-DoEscapeAnalysis is,
// forcing every view to the heap regardless of ordering:
//   mvn -pl aether-connex-api test -Dtest=PacketBufferViewCostTest                        0.0150 a call
//   mvn -pl aether-connex-api test -Dtest=PacketBufferTest,PacketBufferViewCostTest        0.0150 a call
//   mvn -pl aether-connex-api test -Dtest=PacketBufferViewCostTest \
//     -DargLine=-XX:-DoEscapeAnalysis                                                    16.0151 a call
class PacketBufferViewCostTest {

    private static final int CALLS = 2_000_000;

    private static final int WARMUP_CALLS = 400_000;

    private static final int MAX_FRAME_LENGTH = 2_097_151;

    private static final int SEGMENT_LENGTH = 1400;

    private static final int WHOLE_FRAME_PAYLOAD = 4;

    static PacketBuffer escapedView;

    static long guard;

    @Test
    void aViewHeldWhereTheCompilerCannotFollowItCostsSixteenBytesOnEveryDecode() throws Exception {
        final ByteBuf segment = halfArrivedFrame(Unpooled.buffer(SEGMENT_LENGTH + 8));
        try {
            warmUp(() -> decodeHoldingTheViewWhereItEscapes(segment));

            final double perCall = bytesPerCall("escaping",
                    () -> repeat(() -> decodeHoldingTheViewWhereItEscapes(segment)));

            assertThat(perCall)
                    .as("a view is an object header and one reference, and this shape allocates one per decode")
                    .isBetween(12.0d, 32.0d);
        } finally {
            segment.release();
        }
    }

    @Test
    void oneDecodeOfAFrameThatHasNotArrivedAllocatesAtMostTheViewItWraps() throws Exception {
        final ByteBuf segment = halfArrivedFrame(Unpooled.buffer(SEGMENT_LENGTH + 8));
        try {
            warmUp(() -> decodeAsTheFrameDecoderDoes(segment));
            warmUp(() -> decodeHoldingTheViewWhereItEscapes(segment));

            final double confined = bytesPerCall("confined", () -> repeat(() -> decodeAsTheFrameDecoderDoes(segment)));
            final double oneView = bytesPerCall("escaping",
                    () -> repeat(() -> decodeHoldingTheViewWhereItEscapes(segment)));

            assertThat(confined)
                    .as("a decode that reads a length and waits allocates one view at worst and nothing besides")
                    .isLessThanOrEqualTo(oneView + 1.0d);
        } finally {
            segment.release();
        }
    }

    // A whole frame is delivered rather than waited on. Mirrors
    // FrameDecoderUnderrunCostTest.aCompleteFrameArrivingWholeIsActuallyDelivered's own pattern of a
    // correctness-only arm carrying no allocation assertion, because nothing below tells "read
    // nothing at all" from "read and waited" on its own.
    @Test
    void aWholeFrameArrivingCompleteIsDeliveredByTheFramingRead() {
        final ByteBuf arrived = wholeFrame(Unpooled.buffer(WHOLE_FRAME_PAYLOAD + 8));
        try {
            assertThat(decodeThroughTheFramingRead(arrived))
                    .as("a frame whose payload has all arrived is consumed rather than waited on")
                    .isTrue();
            assertThat(arrived.readableBytes())
                    .as("the prefix and exactly the bytes it declared are what the decode consumes")
                    .isZero();
        } finally {
            arrived.release();
        }
    }

    // The one shape only this arm can produce: a length prefix that has not all arrived is answered
    // with VAR_INT_INCOMPLETE and rewound for it, not thrown. A single 0x80 byte is one continuation
    // bit promising a second byte that never comes. Swapping readVarIntIfComplete() for readVarInt()
    // in the arm below still passes every measurement test in this file at the same figure, because
    // both fixtures used for measurement write a complete prefix - this is the test that tells the two
    // reads apart: readVarInt() would throw AC2004, and this arm's catch does not reset the reader
    // index itself (unlike decodeAsTheFrameDecoderDoes's catch above, which does), so readerIndex()
    // would come back 1 and readableBytes() 0 instead of the 0 and 1 asserted here.
    @Test
    void anIncompleteLengthPrefixIsAnsweredAndRewoundRatherThanThrownByTheFramingRead() {
        final ByteBuf onePrefixByte = Unpooled.buffer(1).writeByte(0x80);
        try {
            assertThat(decodeThroughTheFramingRead(onePrefixByte))
                    .as("a length prefix that has not all arrived is VAR_INT_INCOMPLETE for this arm, not a throw")
                    .isFalse();
            assertThat(onePrefixByte.readerIndex())
                    .as("readVarIntIfComplete rewinds for itself; this arm resets nothing a second time")
                    .isZero();
            assertThat(onePrefixByte.readableBytes())
                    .as("the one byte that arrived is left for the next call to see")
                    .isEqualTo(1);
        } finally {
            onePrefixByte.release();
        }
    }

    // The correctness anchor a no-op still passes: a hand-rolled body that parses a length prefix
    // without ever calling PacketBuffer has no view, no readVarIntIfComplete and no canonicity check,
    // so it would accept this. 0x80 0x00 spells the value zero in two bytes where one suffices, and
    // requireCanonical refuses that inside the shared loop both reads call.
    @Test
    void aNonCanonicalLengthPrefixIsRefusedRatherThanAcceptedByTheFramingRead() {
        final ByteBuf nonCanonical = Unpooled.buffer(2).writeByte(0x80).writeByte(0x00);
        try {
            assertThat(decodeThroughTheFramingRead(nonCanonical))
                    .as("a two-byte spelling of a value one byte already names is refused, not accepted")
                    .isFalse();
        } finally {
            nonCanonical.release();
        }
    }

    // The ceiling is one view rather than the zero this read has been measured at, because nothing in
    // this framework decides whether C2 scalar-replaces it. A sweep of fifty separate JVM launches
    // read this arm at 0.0000 bytes a call in every trial, and it stays a ceiling rather than a
    // figure regardless: it is noisy in the refusal count and in the machine, and a green zero is not
    // a promise. VarIntInlineExtentDriver in aether-connex-benchmarks is what re-runs that sweep; its
    // own header carries the command and the meaning of each argument.
    //
    // What this figure measures is "nothing a decode that waits allocates", not "nothing a delivered
    // frame costs": production's FrameDecoder.decode adds a retained slice per frame it actually
    // delivers, which the segment fixture below never reaches because it never completes.
    //
    // A ceiling built only from a byte count cannot fail on a regression that substitutes one
    // sixteen-byte object for another. Measured against a patched production class: an escaping
    // new Object() inside readVarIntIfComplete(), one inside PacketBuffer.wrapping(), and a run under
    // -XX:-DoEscapeAnalysis each read at or under oneView + 1.0 and each passed the byte assertion.
    // So the assertion below checks identity as well as size - jdk.ObjectAllocationSample carries the
    // allocated object's own class - which fails all three while still passing on a default JVM,
    // where scalar replacement may remove the view before either counter sees it. Sampling is not
    // exhaustive, so this is a second question rather than a replacement: the ceiling bounds what a
    // worst case costs, and this bounds what kind of thing a regression is allowed to be.
    @Test
    void aDecodeThatWaitsOnAnIncompleteFrameThroughTheFramingReadAllocatesAtMostTheViewItWraps() throws Exception {
        final ByteBuf segment = halfArrivedFrame(Unpooled.buffer(SEGMENT_LENGTH + 8));
        try {
            warmUp(() -> decodeThroughTheFramingRead(segment));
            warmUp(() -> decodeHoldingTheViewWhereItEscapes(segment));

            final double confined = bytesPerCall("framing", () -> repeat(() -> decodeThroughTheFramingRead(segment)));
            final double oneView = bytesPerCall("escaping",
                    () -> repeat(() -> decodeHoldingTheViewWhereItEscapes(segment)));

            assertThat(confined)
                    .as("the read the framing decode calls allocates one view at worst and nothing besides")
                    .isLessThanOrEqualTo(oneView + 1.0d);

            final Set<String> confinedClasses =
                    allocatedClasses("framing-identity", () -> repeat(() -> decodeThroughTheFramingRead(segment)));
            assertThat(confinedClasses)
                    .as("nothing but a PacketBuffer view is sampled allocating inside this decode")
                    .allSatisfy(name -> assertThat(name).isEqualTo(PacketBuffer.class.getName()));
        } finally {
            segment.release();
        }
    }

    // The readVarInt() arm. Transcribed rather than called, because the callers live in
    // aether-connex-core and in the codecs, which depend on this module and so cannot be depended on
    // from it - that reason is about the module direction and holds whatever the callers do next.
    // What it transcribes is the shape FrameDecoder.decode had before an underrun stopped throwing, around the
    // read Codecs, CodecCombinators's list and map counts and PacketDispatcher's packet ID call -
    // readString and readByteArray's own length prefix instead call the private readVarIntValue()
    // directly and never readVarInt() itself. That read is kept measured here because it is the one
    // with the demonstrated gap: under -XX:-DoEscapeAnalysis it is forced onto the heap exactly as
    // the escaping arm is, at 16.0151 bytes a call, where a class ordering alone does not move it -
    // both orderings in the class comment above read 0.0150 - and where the read FrameDecoder calls
    // today stays near zero across the sweep quoted on the arm that measures it.
    // Its body and its name are part of what was recorded, so neither moves.
    private static boolean decodeAsTheFrameDecoderDoes(final @NotNull ByteBuf in) {
        final int start = in.readerIndex();
        final int length;
        try {
            length = PacketBuffer.wrapping(in).readVarInt();
        } catch (final ProtocolViolationException violation) {
            in.readerIndex(start);
            return false;
        }
        if (length > MAX_FRAME_LENGTH) {
            return false;
        }
        if (in.readableBytes() < length) {
            in.readerIndex(start);
            return false;
        }
        in.skipBytes(length);
        return true;
    }

    // The readVarIntIfComplete() arm, transcribed from FrameDecoder.decode as it stands now for the
    // same module-direction reason as the arm above, with three named divergences rather than a claim
    // of exact fidelity. That read is what the decode has called since an underrun stopped throwing: a length
    // prefix that has not all arrived is answered with VAR_INT_INCOMPLETE rather than thrown, and the
    // read rewinds for itself, which is why that branch resets no reader index here and none in
    // FrameDecoder either. The catch reaches AC2000 and AC2001 only - never AC2004, which is the code
    // this read does not raise. What is not transcribed: FrameDecoder.decode's leading
    // `if (this.refused) { in.skipBytes(...); return; }` gate, because this method is never called
    // twice on the same buffer the way the decoder's own instance state would require to exercise it;
    // `refuse(ctx, in, violation)`, which ends the connection and reports the violation to the
    // pipeline, is stood in for by a bare `return false` here, because this method has no channel to
    // refuse on; and MAX_FRAME_LENGTH is set to the largest value a three-byte VarInt can carry, so
    // the `length > MAX_FRAME_LENGTH` branch below is dead in every call this file makes, though the
    // equivalent branch in FrameDecoder.decode is live against a peer that declares a length no VarInt
    // width bounds for it.
    private static boolean decodeThroughTheFramingRead(final @NotNull ByteBuf in) {
        final int start = in.readerIndex();
        final int length;
        try {
            length = PacketBuffer.wrapping(in).readVarIntIfComplete();
        } catch (final ProtocolViolationException violation) {
            // FrameDecoder ends the connection here and drops what it cumulated, so there is no
            // rewind to transcribe.
            return false;
        }
        if (length == PacketBuffer.VAR_INT_INCOMPLETE) {
            return false;
        }
        if (length > MAX_FRAME_LENGTH) {
            return false;
        }
        if (in.readableBytes() < length) {
            in.readerIndex(start);
            return false;
        }
        in.skipBytes(length);
        return true;
    }

    private static boolean decodeHoldingTheViewWhereItEscapes(final @NotNull ByteBuf in) {
        final int start = in.readerIndex();
        final int length;
        try {
            final PacketBuffer view = PacketBuffer.wrapping(in);
            escapedView = view;
            length = view.readVarInt();
        } catch (final ProtocolViolationException violation) {
            in.readerIndex(start);
            return false;
        }
        if (length > MAX_FRAME_LENGTH) {
            return false;
        }
        if (in.readableBytes() < length) {
            in.readerIndex(start);
            return false;
        }
        in.skipBytes(length);
        return true;
    }

    // A complete three-byte prefix declaring the largest frame the format can name, followed by one
    // segment of it: every decode reads the prefix, finds the payload short and leaves the buffer
    // exactly as it found it, so the loop needs no fixup between calls.
    private static @NotNull ByteBuf halfArrivedFrame(final @NotNull ByteBuf buffer) {
        buffer.writeByte(0xFF).writeByte(0xFF).writeByte(0x7F);
        buffer.writeZero(SEGMENT_LENGTH);
        return buffer;
    }

    // A canonical one-byte prefix and exactly the payload it declares: the one shape in this file a
    // decode is supposed to consume, which is what makes it an anchor rather than a second reading.
    private static @NotNull ByteBuf wholeFrame(final @NotNull ByteBuf buffer) {
        buffer.writeByte(WHOLE_FRAME_PAYLOAD);
        buffer.writeZero(WHOLE_FRAME_PAYLOAD);
        return buffer;
    }

    private static void warmUp(final @NotNull BooleanWork work) {
        long counted = 0;
        for (int call = 0; call < WARMUP_CALLS; call++) {
            counted += work.run() ? 1 : 0;
        }
        guard += counted;
    }

    private static void repeat(final @NotNull BooleanWork work) {
        long counted = 0;
        for (int call = 0; call < CALLS; call++) {
            counted += work.run() ? 1 : 0;
        }
        guard += counted;
    }

    private static double bytesPerCall(final @NotNull String arm, final @NotNull Runnable work) throws Exception {
        final String threadName = "view-cost-" + arm;
        final Path recorded = Files.createTempFile("view-cost-" + arm, ".jfr");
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
            final double perCall = allocatedBy(threadName, recorded) / (double) CALLS;
            System.out.printf("view cost: %s = %.4f bytes a call over %d calls%n", arm, perCall, CALLS);
            return perCall;
        } finally {
            Files.deleteIfExists(recorded);
        }
    }

    // The names of every class jdk.ObjectAllocationSample caught allocating on the given work's own
    // thread. A high throttle (events a second, not bytes) is what makes this catch anything at all
    // over a run this short; the default "off" setting samples by bytes allocated per thread and never
    // fires when a run allocates next to nothing, which is exactly the case this method exists to
    // watch. An empty result means nothing was caught, not that nothing was allocated - the ceiling in
    // bytesPerCall is what the ceiling assertion still leans on for that.
    private static @NotNull Set<String> allocatedClasses(final @NotNull String arm, final @NotNull Runnable work)
            throws Exception {
        final String threadName = "view-cost-identity-" + arm;
        final Path recorded = Files.createTempFile("view-cost-identity-" + arm, ".jfr");
        try {
            try (Recording recording = new Recording()) {
                recording.enable("jdk.ObjectAllocationSample").with("throttle", "10000/s");
                recording.start();
                final Thread worker = new Thread(work, threadName);
                worker.start();
                worker.join();
                recording.stop();
                recording.dump(recorded);
            }
            final Set<String> classes = new HashSet<>();
            try (RecordingFile file = new RecordingFile(recorded)) {
                while (file.hasMoreEvents()) {
                    final RecordedEvent event = file.readEvent();
                    if (event.getThread("eventThread") == null
                            || !threadName.equals(event.getThread("eventThread").getJavaName())) {
                        continue;
                    }
                    classes.add(event.getClass("objectClass").getName());
                }
            }
            return classes;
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

    @FunctionalInterface
    private interface BooleanWork {

        boolean run();
    }
}
