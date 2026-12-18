package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.jfr.CostRecordingSupport;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// What the rejection line costs when nobody has turned it on. Measured with
// jdk.ThreadAllocationStatistics through CostRecordingSupport, one named thread per reading, the
// counter sampled either side of the work.
//
//   mvn -pl aether-connex-core -am test -Dtest=RejectionLoggingCostTest
//
//                                                this class    whole      -XX:-DoEscape
//                                                     alone   module           Analysis
//   PacketDispatcher.unexpected, the level off          0.00    16.00              16.00
//   RejectionReporter.report, the level on            582.78   583.62             592.14
//
// The guard is the whole of the distance between those rows. The facade's placeholder form would
// have evaluated the arguments, boxed the id among them and built the varargs array before the
// level was looked at inside the call, so the top row would have been an array and a boxed Integer
// a refusal however little anyone wanted the line; asking RejectionReporter.isReporting() first is
// what makes it nothing.
//
// The sixteen bytes across the top row are not the line. They are the PacketBuffer view the packet
// id is read through, which appears once readVarIntValue has been compiled on its own and stops
// being inlined into the dispatch - which is what running after this module's other test classes
// changes, and what THE_VIEW_AND_SLACK below leaves room for.
//
// The bottom row is the anchor, and it is taken on RejectionReporter.report directly rather than
// through a refusal: a connection is worth REPORTS_PER_CONNECTION lines and no more, so a million
// refusals with the level on produce eight lines and would read as near zero here - which would be
// the bound working rather than the site being unreachable. That the dispatcher reaches the site at
// all is asserted below, and RejectionReporterTest is where the lines themselves are read.
class RejectionLoggingCostTest {

    // Enough that a line's own few hundred bytes would show as hundreds of bytes a refusal rather
    // than as sampling noise: the counter's own floor across a thread's life is a few hundred bytes.
    private static final int REFUSALS = 1_000_000;

    // Far fewer, because every one of these builds and formats a line. Still three orders of
    // magnitude above the noise floor.
    private static final int REPORTED_LINES = 100_000;

    private static final int WARMUP = 200_000;

    // Fewer, because each of these builds a line: enough to compile the scan and the append chain
    // without spending a hundred megabytes on warming up.
    private static final int LINE_WARMUP = 20_000;

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int PING_ID = 0x00;

    private static final int REGISTERED_IN_ANOTHER_PHASE = 0x02;

    // Registered in no phase and no direction, so a frame carrying it reaches the refusal path.
    private static final int REGISTERED_NOWHERE = 0x2A;

    private static final UnexpectedPacketPolicy DROP = UnexpectedPacketPolicy.drop();

    // A refusal reads the packet id off the frame through a PacketBuffer view, which is sixteen
    // bytes when C2 cannot inline that read into the dispatch and nothing when it can - not this
    // unit's to choose. This bound is the view and some slack, and it sits far below the line, which
    // is what makes it say that no line was built here.
    private static final double THE_VIEW_AND_SLACK = 24.0d;

    // A line is a StringBuilder's array and the String taken off it, several hundred bytes together
    // once the phases are named. The anchor asks for a fraction of one, so that a shorter message or
    // a smaller initial capacity does not turn a passing measurement into a failing one.
    private static final double ONE_LINE = 200.0d;

    static long guard;

    @Test
    void aRefusalAllocatesNothingForTheLineWithTheLevelOffAndBuildsOneWithItOn() throws Exception {
        final Protocol protocol = droppingProtocol();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final Listener listener = new Listener();
        final PacketDispatcher dispatcher = new PacketDispatcher(table, protocol,
                PacketDirection.TO_ACCEPTOR, new PacketListener[]{listener, listener}, LOGIN);
        final EmbeddedChannel rejecting = new EmbeddedChannel(dispatcher);
        final ChannelHandlerContext context = rejecting.pipeline().context(dispatcher);
        // Heap rather than direct: at PARANOID the leak detector's own trace records cost about 2208
        // bytes a read, which is two orders of magnitude above what this test looks for. The frame is
        // retained before each dispatch and released by the dispatcher, so one buffer serves every
        // call and neither the retain nor the release allocates.
        final ByteBuf frame = Unpooled.buffer(8);
        PacketBuffer.wrapping(frame).writeVarInt(REGISTERED_NOWHERE);

        refusals(dispatcher, context, frame, WARMUP);
        try (RecordedLogs warmup = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            lines(protocol, LINE_WARMUP);
            guard += warmup.written();
        }

        final Path recorded = Files.createTempFile("rejection-logging-cost", ".jfr");
        final Map<String, Long> allocated;
        final int framesStillOwnedByThisTest;
        final int writtenByOneRefusal;
        try {
            try (Recording counter = CostRecordingSupport.newAllocationCounter()) {
                counter.start();

                on("rejection-line-off", () -> refusals(dispatcher, context, frame, REFUSALS));

                try (RecordedLogs listening = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
                    on("rejection-line-on", () -> lines(protocol, REPORTED_LINES));
                    guard += listening.written();
                }

                counter.stop();
                counter.dump(recorded);
            }
            allocated = allocatedPerThread(recorded, "rejection-line-off", "rejection-line-on");
            // Read before the release below, because the release is what this is about.
            framesStillOwnedByThisTest = frame.refCnt();
        } finally {
            Files.deleteIfExists(recorded);
            frame.release();
            rejecting.finishAndReleaseAll();
        }

        // A separate connection with the level on, so that "nothing was allocated" cannot also mean
        // "the dispatcher never calls the reporter": this is the one arm where a refusal, rather
        // than a direct call, has to produce a line.
        try (RecordedLogs reachable = RecordedLogs.capturing(RejectionReporter.class, Level.TRACE)) {
            final Protocol second = droppingProtocol();
            final ProtocolTable secondTable = ProtocolTables.of(second);
            final Listener secondListener = new Listener();
            final PacketDispatcher reached = new PacketDispatcher(secondTable, second,
                    PacketDirection.TO_ACCEPTOR, new PacketListener[]{secondListener, secondListener}, LOGIN);
            final EmbeddedChannel channel = new EmbeddedChannel(reached);
            try {
                channel.pipeline().fireChannelRead(oneFrame());
            } finally {
                channel.finishAndReleaseAll();
            }
            writtenByOneRefusal = reachable.written();
        }

        final double lineOff = allocated.get("rejection-line-off") / (double) REFUSALS;
        final double lineOn = allocated.get("rejection-line-on") / (double) REPORTED_LINES;
        System.out.printf("rejection line: %.4f bytes a refusal with the level off, "
                + "%.4f bytes a line with it on%n", lineOff, lineOn);

        assertThat(listener.delivered)
                .as("not one of those frames may have been delivered; a dispatch that found a codec "
                        + "would never reach the refusal path these readings are about")
                .isZero();
        assertThat(framesStillOwnedByThisTest)
                .as("the retain before each call and the dispatcher's own release cancel out, so a "
                        + "count above one is a release this handler skipped")
                .isOne();
        assertThat(writtenByOneRefusal)
                .as("one refusal through a real dispatcher with the level on writes one line, which "
                        + "is what says the guarded call site exists at all rather than having been "
                        + "deleted along with the cost it was measured to avoid")
                .isOne();

        assertThat(lineOn)
                .as("building a line costs the text it is made of; this is the reading that would "
                        + "be zero if the counter had stopped or the reporter did nothing")
                .isGreaterThanOrEqualTo(ONE_LINE);
        assertThat(lineOff)
                .as("and with the level off a refusal allocates only the view it reads the packet "
                        + "id through, which is what it allocated before this unit existed - not a "
                        + "varargs array and a boxed id the compiler was trusted to remove again")
                .isLessThan(THE_VIEW_AND_SLACK);
    }

    // report()'s own javadoc says it asks the level again itself, "because a second answer costs a
    // field read against a scan and a string this method has already paid for" - this is the test
    // that makes that sentence true rather than aspirational. No RecordedLogs capture is open at any
    // point, so every isXxxEnabled question RecordingLogger answers is false and this measures
    // exactly what a caller that forgot its own guard would pay.
    @Test
    void reportCalledDirectlyWithTheLevelOffAllocatesNothingForTheLine() throws Exception {
        final Protocol protocol = droppingProtocol();

        directCalls(protocol, WARMUP);

        final Path recorded = Files.createTempFile("rejection-report-guard-cost", ".jfr");
        final Map<String, Long> allocated;
        try {
            try (Recording counter = CostRecordingSupport.newAllocationCounter()) {
                counter.start();
                on("rejection-report-direct-off", () -> directCalls(protocol, REFUSALS));
                counter.stop();
                counter.dump(recorded);
            }
            allocated = allocatedPerThread(recorded, "rejection-report-direct-off");
        } finally {
            Files.deleteIfExists(recorded);
        }

        final double perCall = allocated.get("rejection-report-direct-off") / (double) REFUSALS;
        System.out.printf("RejectionReporter.report direct, level off: %.4f bytes a call%n", perCall);

        assertThat(perCall)
                .as("report() opens with its own level check, so a call that skipped isReporting() "
                        + "still costs one field read rather than a StringBuilder, a scan of "
                        + "registrations() and the String taken off it")
                .isLessThan(THE_VIEW_AND_SLACK);
    }

    private static void directCalls(final @NotNull Protocol protocol, final int count) {
        for (int call = 0; call < count; call++) {
            RejectionReporter.report(protocol, REGISTERED_NOWHERE, LOGIN, PacketDirection.TO_ACCEPTOR,
                    DROP, false);
        }
        guard++;
    }

    private static void refusals(final @NotNull PacketDispatcher dispatcher,
                                 final @NotNull ChannelHandlerContext context,
                                 final @NotNull ByteBuf frame,
                                 final int count) {
        for (int refusal = 0; refusal < count; refusal++) {
            frame.readerIndex(0);
            frame.retain();
            dispatcher.channelRead(context, frame);
        }
        guard++;
    }

    private static void lines(final @NotNull Protocol protocol, final int count) {
        for (int line = 0; line < count; line++) {
            RejectionReporter.report(protocol, REGISTERED_NOWHERE, LOGIN, PacketDirection.TO_ACCEPTOR,
                    DROP, false);
        }
        guard++;
    }

    private static void on(final @NotNull String threadName, final @NotNull Runnable work)
            throws InterruptedException {
        final Thread worker = new Thread(() -> {
            sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
            work.run();
            sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
        }, threadName);
        worker.start();
        worker.join();
    }

    private static @NotNull Map<String, Long> allocatedPerThread(final @NotNull Path recorded,
                                                                  final @NotNull String @NotNull ... requiredThreads)
            throws Exception {
        final Map<String, long[]> range = new LinkedHashMap<>();
        try (RecordingFile file = new RecordingFile(recorded)) {
            while (file.hasMoreEvents()) {
                final RecordedEvent event = file.readEvent();
                if (!"jdk.ThreadAllocationStatistics".equals(event.getEventType().getName())
                        || event.getThread("thread") == null) {
                    continue;
                }
                final String name = event.getThread("thread").getJavaName();
                final long value = event.getLong("allocated");
                range.compute(name, (ignored, seen) -> seen == null
                        ? new long[]{value, value, 1L}
                        : new long[]{Math.min(seen[0], value), Math.max(seen[1], value), seen[2] + 1L});
            }
        }
        final Map<String, Long> allocated = new LinkedHashMap<>();
        range.forEach((name, seen) -> {
            if (seen[2] > 1L) {
                allocated.put(name, seen[1] - seen[0]);
            }
        });
        assertThat(allocated)
                .as("the counter has to have been sampled on both sides of each reading for any "
                        + "delta to mean anything")
                .containsKeys(requiredThreads);
        return allocated;
    }

    private static void sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork() {
        try {
            Thread.sleep(500);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The measurement thread was interrupted.", interrupted);
        }
    }

    // Direct rather than heap: this one frame's release path is the dispatcher's, and Netty's leak
    // detector never sees an unpooled heap buffer at any detection level.
    private static @NotNull ByteBuf oneFrame() {
        final ByteBuf bytes = Unpooled.directBuffer();
        PacketBuffer.wrapping(bytes).writeVarInt(REGISTERED_NOWHERE);
        return bytes;
    }

    // The dropping policy, so that one connection can refuse a million frames, and a second phase
    // registering the same shape of id so that the scan behind the line has something to find.
    private static @NotNull Protocol droppingProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(DROP))
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, new PingCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, REGISTERED_IN_ANOTHER_PHASE,
                        Ping.class, PingListener.class, new PingCodec())
                .build();
    }

    interface PingListener extends PacketListener {

        void onPing(Ping packet);
    }

    record Ping() implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(this);
        }
    }

    record PingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            return new Ping();
        }
    }

    private static final class Listener implements PingListener {

        private long delivered;

        @Override
        public void onPing(final Ping packet) {
            this.delivered++;
        }
    }
}
