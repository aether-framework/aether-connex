package de.splatgames.aether.connex.core.internal.jfr;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.PacketDispatcher;
import de.splatgames.aether.connex.core.internal.ProtocolTable;
import de.splatgames.aether.connex.core.internal.ProtocolTables;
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
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

// What an emission site costs when nothing is recording. Measured with jdk.ThreadAllocationStatistics,
// the instrument aether-connex-api's PacketBufferViewCostTest built, on one named thread per reading
// with the counter sampled either side of the work.
//
//   mvn -pl aether-connex-core -am test -Dtest=JfrEmissionCostTest
//
//                                       bytes an emission
//                                    default JVM        -XX:-DoEscapeAnalysis
//                                 disabled  enabled    disabled  enabled
//   PhaseSwitch.enterPhase            0.00    40.03        0.00    40.04
//   PacketDispatcher.unexpected       0.00    50.56       16.00    64.02
//
// An event costs one object when it is committed and nothing at all when it is not, in both JVM
// configurations - which is the whole point of the shape the two emission sites use. The
// enablement question is asked off a shared event instance allocated once when the event class is
// initialized, so a disabled path allocates nothing rather than allocating an event object and
// depending on C2 to remove it again; the idiom the JDK's own documentation shows does the latter,
// and an allocation is never written in on the argument that the JIT will scalar-replace it again.
//
// The sixteen bytes in the bottom row under -XX:-DoEscapeAnalysis are not the event. They are the
// PacketBuffer view the packet id is read through, which is what PacketBufferViewCostTest measures
// and what THE_VIEW_AND_SLACK below leaves room for; the event's own cost is the distance between
// the two columns of a pair, which is forty bytes for the phase change and around fifty for the
// rejection whichever way the JVM was run.
//
// The enabled column is the anchor. A counter that had stopped, or an emission site that is never
// reached, reads the same figure in both columns of a pair; only a reading that pays a whole event
// object more with a recording listening says the site ran, and paid nothing without one.
class JfrEmissionCostTest {

    // Enough that a single event object per emission would show as tens of bytes an emission rather
    // than as sampling noise: the counter's own floor across a thread's life is a few hundred bytes.
    private static final int EMISSIONS = 1_000_000;

    // Far fewer, because every one of these writes an event into the JFR repository and the counter
    // recording's dump has to be read back past all of them. Still three orders of magnitude above
    // the noise floor. Odd on purpose: this is the last of the three phaseChanges calls the
    // connection sees, and an odd count is the one thing that tells a run of bounces that actually
    // moved the connection apart from a body that was deleted - see the assertion on connection.phase()
    // below.
    private static final int RECORDED_EMISSIONS = 100_001;

    private static final int WARMUP = 200_000;

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    // Registered in no phase and no direction, so a frame carrying it reaches the one path that
    // refuses a packet for its id.
    private static final int UNREGISTERED_ID = 0x07;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    // An event object is forty bytes and up: the header, two longs the recorder fills in for the
    // start time and the duration, and one slot per field. The anchor asks for most of one rather
    // than for either measured figure, so a different header layout or a field added to one of the
    // two events does not turn a passing measurement into a failing one.
    private static final double ONE_EVENT = 32.0d;

    // A phase change allocates nothing of its own, so the disabled reading is the whole of what the
    // emission site costs and anything above a byte an emission is an object this path did not have
    // before.
    private static final double NOTHING_AN_EMISSION = 1.0d;

    // A refusal reads the packet id off the frame through a PacketBuffer view, which is sixteen
    // bytes when C2 cannot inline that read into the dispatch and nothing when it can - not this
    // unit's to choose, and the whole of what PacketBufferViewCostTest measures. This bound is the
    // view and some slack, and it sits below one event object, which is what makes it say that no
    // event was allocated here.
    private static final double THE_VIEW_AND_SLACK = 24.0d;

    static long guard;

    @Test
    void neitherEmissionSiteAllocatesWithTheEventsDisabledAndBothAllocateAnEventWithThemEnabled()
            throws Exception {
        final EmbeddedChannel switching = new EmbeddedChannel();
        final Connection connection = ConnexChannel
                .forProtocol(bouncingProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(switching, (phase, established) -> new Listener());

        final Protocol dropping = droppingProtocol();
        final ProtocolTable table = ProtocolTables.of(dropping);
        final Listener listener = new Listener();
        final PacketDispatcher dispatcher = new PacketDispatcher(table, dropping,
                PacketDirection.TO_ACCEPTOR, new PacketListener[]{listener}, LOGIN);
        final EmbeddedChannel rejecting = new EmbeddedChannel(dispatcher);
        final ChannelHandlerContext context = rejecting.pipeline().context(dispatcher);
        // Heap rather than direct: at PARANOID the leak detector's own trace records cost about 2208
        // bytes a read, which is two orders of magnitude above the object this test looks for. The
        // frame is retained before each dispatch and released by the dispatcher, so one buffer
        // serves every call and neither the retain nor the release allocates.
        final ByteBuf frame = Unpooled.buffer(8);
        PacketBuffer.wrapping(frame).writeVarInt(UNREGISTERED_ID);

        phaseChanges(connection, WARMUP);
        rejections(dispatcher, context, frame, WARMUP);

        final Path recorded = Files.createTempFile("jfr-emission-cost", ".jfr");
        final Map<String, Long> allocated;
        final int framesStillOwnedByThisTest;
        try {
            try (Recording counter = CostRecordingSupport.newAllocationCounter()) {
                counter.start();

                on("phase-change-disabled", () -> phaseChanges(connection, EMISSIONS));
                on("packet-rejected-disabled", () -> rejections(dispatcher, context, frame, EMISSIONS));

                try (Recording listening = new Recording()) {
                    listening.enable(PhaseChangedEvent.class);
                    // Throttle off: this measurement asks what one committed event costs, and
                    // PacketRejectedEvent's default 100/s throttle would otherwise turn almost every
                    // one of RECORDED_EMISSIONS calls into the disabled-shaped path this test already
                    // reads separately, leaving nothing left to measure the committed cost against.
                    listening.enable(PacketRejectedEvent.class).with("throttle", "off");
                    listening.start();
                    on("phase-change-enabled", () -> phaseChanges(connection, RECORDED_EMISSIONS));
                    on("packet-rejected-enabled",
                            () -> rejections(dispatcher, context, frame, RECORDED_EMISSIONS));
                    listening.stop();
                }

                counter.stop();
                counter.dump(recorded);
            }
            allocated = allocatedPerThread(recorded);
            // Read before the release below, because the release is what this is about.
            framesStillOwnedByThisTest = frame.refCnt();
        } finally {
            Files.deleteIfExists(recorded);
            frame.release();
            rejecting.finishAndReleaseAll();
            switching.finishAndReleaseAll();
        }

        final double changeDisabled = allocated.get("phase-change-disabled") / (double) EMISSIONS;
        final double rejectDisabled = allocated.get("packet-rejected-disabled") / (double) EMISSIONS;
        final double changeEnabled = allocated.get("phase-change-enabled") / (double) RECORDED_EMISSIONS;
        final double rejectEnabled = allocated.get("packet-rejected-enabled") / (double) RECORDED_EMISSIONS;
        System.out.printf("phase change:    %.4f bytes an emission disabled, %.4f enabled%n",
                changeDisabled, changeEnabled);
        System.out.printf("packet rejected: %.4f bytes an emission disabled, %.4f enabled%n",
                rejectDisabled, rejectEnabled);

        assertThat(listener.delivered)
                .as("not one of those frames may have been delivered; a dispatch that found a codec "
                        + "would never reach the refusal path these readings are about")
                .isZero();
        assertThat(framesStillOwnedByThisTest)
                .as("the retain before each call and the dispatcher's own release cancel out, so a "
                        + "count above one is a release this handler skipped")
                .isOne();
        assertThat(connection.phase())
                .as("the connection started in login and the last of the three phaseChanges calls "
                        + "runs an odd count, so ending in play is only true if every one of those "
                        + "calls actually moved it - an even count here would read login whether "
                        + "every bounce ran or the body of enterPhase had been deleted entirely")
                .isEqualTo(PLAY);

        assertThat(changeEnabled)
                .as("with a recording listening, a phase change allocates the event it commits; "
                        + "this is the reading that would be zero if the counter had stopped or the "
                        + "emission site were never reached")
                .isGreaterThanOrEqualTo(ONE_EVENT);
        assertThat(rejectEnabled)
                .as("and a refusal allocates one on top of whatever the refusal itself costs, which "
                        + "is what says this second site is reached at all")
                .isGreaterThanOrEqualTo(rejectDisabled + ONE_EVENT);
        assertThat(changeDisabled)
                .as("with nothing listening, a phase change allocates nothing at all - not an event "
                        + "object the compiler was trusted to remove again")
                .isLessThan(NOTHING_AN_EMISSION);
        assertThat(rejectDisabled)
                .as("and a refusal allocates only the view it reads the packet id through, which is "
                        + "what it allocated before this unit existed")
                .isLessThan(THE_VIEW_AND_SLACK);
    }

    private static void phaseChanges(final @NotNull Connection connection, final int emissions) {
        for (int emission = 0; emission < emissions; emission++) {
            connection.enterPhase((emission & 1) == 0 ? PLAY : LOGIN);
        }
        guard++;
    }

    private static void rejections(final @NotNull PacketDispatcher dispatcher,
                                   final @NotNull ChannelHandlerContext context,
                                   final @NotNull ByteBuf frame,
                                   final int emissions) {
        for (int emission = 0; emission < emissions; emission++) {
            frame.readerIndex(0);
            frame.retain();
            dispatcher.channelRead(context, frame);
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

    private static @NotNull Map<String, Long> allocatedPerThread(final @NotNull Path recorded)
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
                .as("the counter has to have been sampled on both sides of each of the four "
                        + "readings for any delta to mean anything")
                .containsKeys("phase-change-disabled", "packet-rejected-disabled",
                        "phase-change-enabled", "packet-rejected-enabled");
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

    private static @NotNull Protocol bouncingProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    // The dropping policy rather than the closing one, because the loop below has to be able to
    // refuse a million frames on one connection, and rather than the custom one, because a custom
    // callback is handed a PacketContext this measurement would then be reading through.
    private static @NotNull Protocol droppingProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    record Hello(String name) implements Packet<HelloListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull HelloListener listener) {
            listener.onHello(this);
        }
    }

    record HelloCodec() implements Codec<Hello> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Hello value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Hello decode(final @NotNull PacketBuffer buffer) {
            return new Hello(buffer.readString(LARGEST_NAME));
        }
    }

    private static final class Listener implements HelloListener {

        private long delivered;

        @Override
        public void onHello(final Hello packet) {
            this.delivered++;
        }
    }
}
