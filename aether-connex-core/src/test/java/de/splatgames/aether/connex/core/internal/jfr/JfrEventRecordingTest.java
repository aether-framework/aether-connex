package de.splatgames.aether.connex.core.internal.jfr;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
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
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JfrEventRecordingTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MOVE_ID = 0x01;

    // Registered in login and in no other phase, so a frame carrying it after the switch reaches the
    // one path that refuses a packet for its id.
    private static final int PING_ID = 0x07;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final String PHASE_CHANGED = "de.splatgames.aether.connex.PhaseChanged";

    private static final String PACKET_REJECTED = "de.splatgames.aether.connex.PacketRejected";

    @Test
    void aRecordingHoldsThePhaseChangeAndTheRejectionTheConnectionItselfProducedWithEveryFieldSet()
            throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable(PhaseChangedEvent.class);
                recording.enable(PacketRejectedEvent.class);
                recording.start();

                final Connection connection = ConnexChannel
                        .forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                connection.enterPhase(PLAY);
                channel.pipeline().fireChannelRead(framed(PING_ID, "ada"));
                assertThatThrownBy(channel::checkException)
                        .as("play closes on a packet it does not expect, and consuming that here is "
                                + "what lets the channel be finished below")
                        .isInstanceOf(ProtocolViolationException.class);

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(events)
                .as("this connection changed phase once and refused one packet, and a recording of "
                        + "the run it did that in is where an operator would go looking for both")
                .hasSize(2);
        final RecordedEvent changed = onlyOneOf(events, PHASE_CHANGED);
        assertThat(changed.getString("connection"))
                .as("the identity has to be the channel's own, or the two events cannot be read "
                        + "together")
                .isEqualTo(identity);
        assertThat(changed.getString("fromPhase"))
                .as("a PhaseId field would be dropped from the recording without a word, so the "
                        + "value rather than the event's presence is what this asserts")
                .isEqualTo("login");
        assertThat(changed.getString("toPhase")).isEqualTo("play");

        final RecordedEvent rejected = onlyOneOf(events, PACKET_REJECTED);
        assertThat(rejected.getString("connection")).isEqualTo(identity);
        assertThat(rejected.getString("phase"))
                .as("the phase the frame arrived in, which is the one the switch above moved into")
                .isEqualTo("play");
        assertThat(rejected.getString("direction"))
                .as("a PacketDirection field would be dropped from the recording just as silently "
                        + "as a PhaseId one")
                .isEqualTo("TO_ACCEPTOR");
        assertThat(rejected.getInt("packetId")).isEqualTo(PING_ID);
    }

    @Test
    void aTransitionTheProtocolRefusesLeavesNoPhaseChangeInTheRecording() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable(PhaseChangedEvent.class);
                recording.enable(PacketRejectedEvent.class);
                recording.start();

                final Connection connection = ConnexChannel
                        .forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                connection.enterPhase(PLAY);
                assertThatThrownBy(() -> connection.enterPhase(LOGIN))
                        .as("this protocol declares login to play and nothing back again")
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageContaining("declares none from \"play\" to \"login\"");

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(events)
                .as("an event is committed after all three copies of the phase have moved, so a "
                        + "transition the protocol never declared leaves the one event the legal "
                        + "move made and nothing else")
                .hasSize(1);
        assertThat(onlyOneOf(events, PHASE_CHANGED).getString("toPhase")).isEqualTo("play");
    }

    @Test
    void aPacketRefusedUnderADroppingPolicyIsRecordedEvenThoughNothingIsThrownAndNothingIsClosed()
            throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable(PacketRejectedEvent.class);
                recording.start();

                ConnexChannel
                        .forProtocol(droppingProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                channel.pipeline().fireChannelRead(framed(PING_ID, "ada"));

                assertThat(channel.isOpen())
                        .as("a dropping phase reads on, which is what makes this the case an "
                                + "exception and a diagnostic code would never record")
                        .isTrue();

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(events).hasSize(1);
        assertThat(onlyOneOf(events, PACKET_REJECTED).getInt("packetId")).isEqualTo(PING_ID);
    }

    @Test
    void aFloodOfRejectionsUnderTheDefaultThrottleRecordsFewerEventsThanRejections() throws Exception {
        final int rejections = 5_000;
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                // The default throttle, not overridden: this is the shape an operator gets from
                // "jcmd JFR.start" or "-XX:StartFlightRecording" with no arguments, once the event is
                // enabled by name.
                recording.enable(PacketRejectedEvent.class);
                recording.start();

                ConnexChannel
                        .forProtocol(droppingProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                for (int rejection = 0; rejection < rejections; rejection++) {
                    channel.pipeline().fireChannelRead(framed(PING_ID, "ada"));
                }

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(events.size())
                .as("a peer that writes an unregistered id as fast as the socket allows must not be "
                        + "able to make this connection commit one event a rejection; the default "
                        + "throttle is what keeps the count below the number of rejections actually "
                        + "driven")
                .isLessThan(rejections);
    }

    @Test
    void aRunWithTheEventsDisabledRecordsNeitherOfThem() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                // An unconfigured recording enables a custom event by default, so the two have to be
                // switched off by name for this to be a run with the recording off rather than on.
                recording.enable("jdk.JavaMonitorEnter");
                recording.disable(PhaseChangedEvent.class);
                recording.disable(PacketRejectedEvent.class);
                recording.start();

                final Connection connection = ConnexChannel
                        .forProtocol(droppingProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                connection.enterPhase(PLAY);
                channel.pipeline().fireChannelRead(framed(PING_ID, "ada"));

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(events)
                .as("the same two paths ran; what differs is that nothing was listening, and an "
                        + "emission site that ignored the question would show up here")
                .isEmpty();
    }

    @Test
    void aRejectionUnderACustomPolicyThatOnlyRecordsIsCommittedOnceAlongsideTheCallback()
            throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<PacketContext> seen = new ArrayList<>();
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable(PacketRejectedEvent.class);
                recording.start();

                ConnexChannel
                        .forProtocol(customProtocol(seen::add), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                channel.pipeline().fireChannelRead(framed(PING_ID, "ada"));

                assertThat(channel.isOpen())
                        .as("a custom policy that only records carries no obligation to close the "
                                + "connection")
                        .isTrue();

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(seen)
                .as("the callback has to have run for this to be the custom policy this test is about")
                .hasSize(1);
        assertThat(events).hasSize(1);
        assertThat(onlyOneOf(events, PACKET_REJECTED).getInt("packetId")).isEqualTo(PING_ID);
    }

    @Test
    void aRejectionUnderACustomPolicyThatThrowsIsStillCommittedExactlyOnce() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable(PacketRejectedEvent.class);
                recording.start();

                ConnexChannel
                        .forProtocol(customProtocol(context -> {
                            throw new IllegalStateException("the callback refuses this packet loudly");
                        }), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                channel.pipeline().fireChannelRead(framed(PING_ID, "ada"));

                assertThatThrownBy(channel::checkException)
                        .as("the callback's own exception is not swallowed by the policy or by this "
                                + "dispatcher")
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("refuses this packet loudly");

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(events)
                .as("the rejection is announced before the policy runs, so a callback that throws "
                        + "afterward must not have erased the record that the rejection happened")
                .hasSize(1);
        assertThat(onlyOneOf(events, PACKET_REJECTED).getInt("packetId")).isEqualTo(PING_ID);
    }

    @Test
    void aTransitionRefusedForAnUnprotectedChannelLeavesNoPhaseChangeInTheRecording() throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable(PhaseChangedEvent.class);
                recording.enable(PacketRejectedEvent.class);
                recording.start();

                final Connection connection = ConnexChannel
                        .forProtocol(encryptedTargetProtocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                assertThatThrownBy(() -> connection.enterPhase(PLAY))
                        .as("nothing ahead of the frame decoder in this pipeline protects the channel, "
                                + "so the move into an encrypted phase is refused with AC3004 before any "
                                + "of the three phase copies move")
                        .isInstanceOf(PhaseBoundaryRefusedException.class);

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(events)
                .as("a phase move refused for an unprotected channel never reaches the point in "
                        + "PhaseSwitch.enterPhase that commits the event, so the recording is an "
                        + "account of what actually happened rather than of what was asked for")
                .isEmpty();
    }

    @Test
    void aPhaseMoveOnAConnectionAlreadyEndedByARejectionLeavesNoFurtherEventInTheRecording()
            throws Exception {
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Listener listener = new Listener();
        final String identity = channel.id().asLongText();
        final Path recorded = Files.createTempFile("connex-events", ".jfr");
        final List<RecordedEvent> events;
        try {
            try (Recording recording = new Recording()) {
                recording.enable(PhaseChangedEvent.class);
                recording.enable(PacketRejectedEvent.class);
                recording.start();

                final Connection connection = ConnexChannel
                        .forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                        .install(channel, (phase, established) -> listener);
                // The closing policy is this protocol's default, so this ends the dispatcher: the one
                // packet id neither phase registers.
                channel.pipeline().fireChannelRead(framed(PING_ID + 1, "ada"));
                assertThatThrownBy(channel::checkException)
                        .as("closing on a packet it does not expect is what leaves the dispatcher "
                                + "refusing everything that follows")
                        .isInstanceOf(ProtocolViolationException.class);

                assertThatCode(() -> connection.enterPhase(PLAY))
                        .as("a connection whose dispatcher has already ended it is left exactly where "
                                + "it is by PhaseSwitch.enterPhase rather than moved or refused")
                        .doesNotThrowAnyException();

                recording.stop();
                recording.dump(recorded);
            }
            events = eventsFor(identity, recorded);
        } finally {
            Files.deleteIfExists(recorded);
            channel.finishAndReleaseAll();
        }

        assertThat(events)
                .as("the rejection that ended the dispatcher is the one event this run produced; the "
                        + "enterPhase call afterward returns before the point that commits a "
                        + "PhaseChangedEvent, and the recording must not show a change that never "
                        + "happened")
                .hasSize(1);
        assertThat(onlyOneOf(events, PACKET_REJECTED).getInt("packetId")).isEqualTo(PING_ID + 1);
    }

    private static @NotNull RecordedEvent onlyOneOf(final @NotNull List<RecordedEvent> events,
                                                    final @NotNull String eventName) {
        final List<RecordedEvent> matching = events.stream()
                .filter(event -> eventName.equals(event.getEventType().getName()))
                .toList();
        assertThat(matching)
                .as("exactly one " + eventName + " was expected for this connection")
                .hasSize(1);
        return matching.getFirst();
    }

    // Filtered by the connection the test itself drove rather than by event type alone: JFR is a
    // property of the JVM, and a recording started here would otherwise also hold whatever another
    // connection in this suite happened to do while it was running.
    private static @NotNull List<RecordedEvent> eventsFor(final @NotNull String identity,
                                                          final @NotNull Path recorded) throws Exception {
        final List<RecordedEvent> mine = new ArrayList<>();
        try (RecordingFile file = new RecordingFile(recorded)) {
            while (file.hasMoreEvents()) {
                final RecordedEvent event = file.readEvent();
                final String name = event.getEventType().getName();
                if (!PHASE_CHANGED.equals(name) && !PACKET_REJECTED.equals(name)) {
                    continue;
                }
                if (identity.equals(event.getString("connection"))) {
                    mine.add(event);
                }
            }
        }
        return mine;
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, new PingCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, MOVE_ID,
                        Move.class, MoveListener.class, new MoveCodec())
                .build();
    }

    private static @NotNull Protocol droppingProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declarePhase(PLAY, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop()))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, MOVE_ID,
                        Move.class, MoveListener.class, new MoveCodec())
                .build();
    }

    // A phase with the third of the sealed policy's cases, so a rejection here is committed before
    // the callback the row hands the packet context to runs.
    private static @NotNull Protocol customProtocol(final UnexpectedPacketPolicy.@NotNull Callback callback) {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.custom(callback)))
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    // A plaintext phase that declares a transition into one requiring encryption, with no encryption
    // installed anywhere in the pipeline - the one shape that reaches EncryptionGate's AC3004 refusal
    // from inside PhaseSwitch.enterPhase.
    private static @NotNull Protocol encryptedTargetProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    // Direct rather than heap: Netty's leak detector never sees an unpooled heap buffer at any
    // level, and this buffer is handed to a decoder that owns and releases it.
    private static @NotNull ByteBuf framed(final int packetId, final @NotNull String name) {
        final ByteBuf payload = Unpooled.directBuffer();
        final PacketBuffer body = PacketBuffer.wrapping(payload);
        body.writeVarInt(packetId);
        body.writeString(name);
        final ByteBuf frame = Unpooled.directBuffer();
        PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
        frame.writeBytes(payload);
        payload.release();
        return frame;
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    interface MoveListener extends PacketListener {

        void onMove(Move packet);
    }

    interface PingListener extends PacketListener {

        void onPing(Ping packet);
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

    record Move(String name) implements Packet<MoveListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull MoveListener listener) {
            listener.onMove(this);
        }
    }

    record Ping(String name) implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(this);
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

    record MoveCodec() implements Codec<Move> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Move value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Move decode(final @NotNull PacketBuffer buffer) {
            return new Move(buffer.readString(LARGEST_NAME));
        }
    }

    record PingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            return new Ping(buffer.readString(LARGEST_NAME));
        }
    }

    private static final class Listener implements HelloListener, MoveListener, PingListener {

        @Override
        public void onHello(final Hello packet) {
        }

        @Override
        public void onMove(final Move packet) {
        }

        @Override
        public void onPing(final Ping packet) {
        }
    }
}
