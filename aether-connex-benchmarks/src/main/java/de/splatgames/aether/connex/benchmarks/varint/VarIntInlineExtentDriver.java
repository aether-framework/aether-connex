package de.splatgames.aether.connex.benchmarks.varint;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Locale;
import java.util.logging.Level;
import java.util.logging.Logger;

// A measurement instrument for the VarInt inlining record, not a Surefire test and not a JMH
// benchmark: the figure it produces depends on how many refusals a driver takes through
// PacketBuffer.readVarInt() before C2 has profiled the throwing branches as hot, and the record this
// class rebuilds was found unverifiable precisely because that dependency lived only in a comment,
// with no driver anyone else could run. It stays out of aether-connex-api/src/test/java on purpose:
// there is no defensible pass/fail threshold on a refusal count to gate a build on, only a figure to
// read and compare against what this class's own javadoc says it produced.
//
// Run it directly with java, not through Maven's Surefire fork, because -XX:+LogCompilation and
// -XX:CompileCommand have to be seen at JVM start-up:
//
//   mvn -pl aether-connex-benchmarks -am compile
//   java -XX:+UnlockDiagnosticVMOptions -XX:+LogCompilation -XX:LogFile=<path> \
//        -cp <api and core target/classes, this module's target/classes, the netty-buffer jar> \
//        de.splatgames.aether.connex.benchmarks.varint.VarIntInlineExtentDriver \
//            <refusals> <trials> [varint|varintifcomplete|stringbuilder]
//
// <refusals> is how many times each trial drives the chosen read into a refusal before it measures;
// <trials> is how many independent measurements to print. The third argument picks the read: the
// default, "varint", drives PacketBuffer.readVarInt() - the read Codecs, CodecCombinators's list and
// map counts and PacketDispatcher's packet ID call, not readString or readByteArray's length prefix,
// which call the private readVarIntValue() directly and never readVarInt() itself;
// "varintifcomplete" drives PacketBuffer.readVarIntIfComplete() -
// the read FrameDecoder.decode calls since an underrun stopped throwing, whose "incomplete" answer is not a throw
// at all, so only its tooLong and non-canonical shapes contribute a refusal; "stringbuilder" switches
// from the real PacketBuffer to a standalone reproduction of the rejected candidate that builds its
// refusal messages with StringBuilder instead of concatenation - that candidate is not PacketBuffer
// and this class does not modify PacketBuffer to test it, because the row that rejected it did not
// authorise building it into the production reader.
//
// Each trial's own bytes-a-call figure comes out of the same jdk.jfr.ThreadAllocationStatistics
// technique PacketBufferViewCostTest uses, reproduced here rather than reinvented, because the point
// of this class is to add the missing driver, not a second way of reading an allocation delta.
final class VarIntInlineExtentDriver {

    // A logger rather than System.out: ModuleBoundaryTest.noPrintingToStandardStreams forbids the
    // latter everywhere but de.splatgames.aether.connex.examples, and this class is not an example -
    // it is read by running it, the same as the two mvn -Dtest= commands its javadoc names, but the
    // destination stays the operator's to redirect rather than hardcoded.
    private static final Logger LOG = Logger.getLogger(VarIntInlineExtentDriver.class.getName());

    private static final int SEGMENT_LENGTH = 1400;

    private static final int MAX_FRAME_LENGTH = 2_097_151;

    private static final int DECODE_CALLS = 2_000_000;

    private static final int WARMUP_DECODES = 400_000;

    private static long guard;

    private VarIntInlineExtentDriver() {
    }

    public static void main(final String[] args) throws Exception {
        final long refusals = args.length > 0 ? Long.parseLong(args[0]) : 20_000L;
        final int trials = args.length > 1 ? Integer.parseInt(args[1]) : 5;
        final Mode mode = args.length > 2 ? Mode.named(args[2]) : Mode.VAR_INT;

        for (int trial = 1; trial <= trials; trial++) {
            final double bytesPerCall = runOneTrial(refusals, mode);
            LOG.log(Level.INFO, String.format(Locale.ROOT,
                    "trial %d/%d refusals=%d mode=%s confined=%.4f bytes a call",
                    trial, trials, refusals, mode, bytesPerCall));
        }
        LOG.log(Level.INFO, () -> "guard=" + guard);
    }

    private static double runOneTrial(final long refusals, final Mode mode) throws Exception {
        final ByteBuf tooLongInput = Unpooled.buffer(8)
                .writeByte(0xFF).writeByte(0xFF).writeByte(0xFF).writeByte(0xFF);
        final ByteBuf nonCanonicalInput = Unpooled.buffer(8).writeByte(0x80).writeByte(0x00);
        final ByteBuf underrunInput = Unpooled.buffer(8).writeByte(0x80);
        final ByteBuf frame = halfArrivedFrame(Unpooled.buffer(SEGMENT_LENGTH + 8));
        try {
            for (long refusal = 0; refusal < refusals; refusal++) {
                driveOneRefusal(refusal, tooLongInput, nonCanonicalInput, underrunInput, mode);
            }
            for (int decode = 0; decode < WARMUP_DECODES; decode++) {
                guard += decodeOnce(frame, mode) ? 1 : 0;
            }
            return bytesPerCall(() -> {
                for (int decode = 0; decode < DECODE_CALLS; decode++) {
                    guard += decodeOnce(frame, mode) ? 1 : 0;
                }
            });
        } finally {
            tooLongInput.release();
            nonCanonicalInput.release();
            underrunInput.release();
            frame.release();
        }
    }

    // Cycles the refusal shapes the chosen read reaches, in the same proportion
    // PacketBufferTest.malformedInputRaisesOnlyAProtocolViolationFromEveryRead drives them for
    // readVarInt(); readVarIntIfComplete() answers VAR_INT_INCOMPLETE rather than throwing on the
    // underrun shape, so that shape is skipped for that mode rather than counted as a refusal.
    private static void driveOneRefusal(final long index, final ByteBuf tooLongInput,
                                        final ByteBuf nonCanonicalInput, final ByteBuf underrunInput,
                                        final Mode mode) {
        final int shapes = mode == Mode.VAR_INT_IF_COMPLETE ? 2 : 3;
        final ByteBuf input;
        switch ((int) (index % shapes)) {
            case 0 -> input = tooLongInput;
            case 1 -> input = nonCanonicalInput;
            default -> input = underrunInput;
        }
        final int start = input.readerIndex();
        try {
            read(input, mode);
        } catch (final ProtocolViolationException refused) {
            guard += 1;
        } finally {
            input.readerIndex(start);
        }
    }

    private static boolean decodeOnce(final ByteBuf in, final Mode mode) {
        final int start = in.readerIndex();
        final int length;
        try {
            length = read(in, mode);
        } catch (final ProtocolViolationException refused) {
            in.readerIndex(start);
            return false;
        }
        if (length == PacketBuffer.VAR_INT_INCOMPLETE) {
            return false;
        }
        if (length > MAX_FRAME_LENGTH || in.readableBytes() < length) {
            in.readerIndex(start);
            return false;
        }
        in.skipBytes(length);
        return true;
    }

    private static int read(final ByteBuf in, final Mode mode) {
        return switch (mode) {
            case VAR_INT -> PacketBuffer.wrapping(in).readVarInt();
            case VAR_INT_IF_COMPLETE -> PacketBuffer.wrapping(in).readVarIntIfComplete();
            case STRING_BUILDER_CANDIDATE -> StringBuilderCandidate.readVarInt(in);
        };
    }

    private enum Mode {
        VAR_INT,
        VAR_INT_IF_COMPLETE,
        STRING_BUILDER_CANDIDATE;

        private static Mode named(final String name) {
            return switch (name) {
                case "varint" -> VAR_INT;
                case "varintifcomplete" -> VAR_INT_IF_COMPLETE;
                case "stringbuilder" -> STRING_BUILDER_CANDIDATE;
                default -> throw new IllegalArgumentException("Unknown mode: " + name);
            };
        }
    }

    // A complete three-byte prefix declaring the largest frame the format can name, followed by one
    // segment of it, exactly as PacketBufferViewCostTest.halfArrivedFrame builds it.
    private static ByteBuf halfArrivedFrame(final ByteBuf buffer) {
        buffer.writeByte(0xFF).writeByte(0xFF).writeByte(0x7F);
        buffer.writeZero(SEGMENT_LENGTH);
        return buffer;
    }

    private static double bytesPerCall(final Runnable work) throws Exception {
        final String threadName = "varint-inline-extent-driver";
        final Path recorded = Files.createTempFile("varint-inline-extent", ".jfr");
        try {
            try (Recording recording = new Recording()) {
                recording.enable("jdk.ThreadAllocationStatistics").withPeriod(Duration.ofMillis(10));
                recording.start();
                final Thread worker = new Thread(() -> {
                    sleepSoTheCounterIsSampledOnBothSidesOfTheWork();
                    work.run();
                    sleepSoTheCounterIsSampledOnBothSidesOfTheWork();
                }, threadName);
                worker.start();
                worker.join();
                recording.stop();
                recording.dump(recorded);
            }
            return allocatedBy(threadName, recorded) / (double) DECODE_CALLS;
        } finally {
            Files.deleteIfExists(recorded);
        }
    }

    private static long allocatedBy(final String threadName, final Path recorded) throws Exception {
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
        // Without this, a trial in which jdk.ThreadAllocationStatistics never names the worker thread
        // - the counter's sampling period raced the 300ms the work is wrapped in, or the event was
        // dropped - leaves lowest at Long.MAX_VALUE and highest at Long.MIN_VALUE, and highest - lowest
        // overflows to 1, printing a bytes-a-call figure near zero that looks exactly like a real
        // measurement of "nothing allocated." A run that measured nothing must not be printed as a
        // measured zero.
        if (samples < 2) {
            throw new IllegalStateException(
                    "The counter was not sampled on both sides of the work for thread '" + threadName
                            + "' (" + samples + " sample(s)); this trial measured nothing, not zero.");
        }
        return highest - lowest;
    }

    private static void sleepSoTheCounterIsSampledOnBothSidesOfTheWork() {
        try {
            Thread.sleep(150);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The measurement thread was interrupted.", interrupted);
        }
    }
}
