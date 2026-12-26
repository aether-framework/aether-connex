package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

interface GreetingConversation {

    PhaseId LOGIN = PhaseId.of("login");

    PhaseId REPORTING = PhaseId.of("reporting");

    int HELLO_ID = 0x00;

    int GREETING_ID = 0x00;

    int BOGUS_ID = 0x00;

    int MAX_FRAME_LENGTH = 1024;

    int LARGEST_NAME = 64;

    int MANY = 16;

    void connect(@NotNull Protocol protocol,
                 @NotNull ListenerFactory acceptorListeners,
                 @NotNull ListenerFactory initiatorListeners,
                 int maxFrameLength);

    @NotNull Connection acceptorSide();

    @NotNull Connection initiatorSide();

    void awaitUntil(@NotNull BooleanSupplier condition);

    @Test
    default void aHelloIsAnsweredWithAGreetingCarryingTheSameName() {
        final Heard heard = new Heard();
        connect(protocol(), answering(), listening(heard), MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(heard.names()).containsExactly("ada");
    }

    @Test
    default void everyGreetingArrivesInTheOrderTheSendsReturnedIn() {
        final Heard heard = new Heard();
        connect(protocol(), answering(), listening(heard), MAX_FRAME_LENGTH);
        final List<String> sent = new ArrayList<>();
        for (int index = 0; index < MANY; index++) {
            final String name = "name-" + index;
            sent.add(name);
            acceptorSide().send(new Greeting(name));
        }

        awaitUntil(() -> heard.names().size() == MANY);
        assertThat(heard.names()).isEqualTo(sent);
    }

    @Test
    default void closingOneEndRunsTheCloseListenerTheOtherEndRegistered() {
        final Heard heard = new Heard();
        connect(protocol(), answering(), listening(heard), MAX_FRAME_LENGTH);
        final AtomicBoolean ended = new AtomicBoolean();
        initiatorSide().onClose(closed -> ended.set(true));

        acceptorSide().close();

        awaitUntil(ended::get);
        assertThat(ended).isTrue();
    }

    @Test
    default void aConnectRefusedForAnUnspeakableFrameLimitLeavesTheTierAsUnconnectedAsBeforeTheCall() {
        assertThatThrownBy(() -> connect(protocol(), answering(), listening(new Heard()), 0))
                .as("a frame limit of zero is refused before either end is built")
                .isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(this::acceptorSide)
                .as("a refused connect must not leave a channel behind with no connection to match it")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no connection yet");
        assertThatThrownBy(this::initiatorSide)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("no connection yet");

        final Heard heard = new Heard();
        connect(protocol(), answering(), listening(heard), MAX_FRAME_LENGTH);
        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(heard.names()).containsExactly("ada");
    }

    @Test
    default void aFrameWithTrailingBytesClosesBothEndsRatherThanBeingDelivered() {
        final AtomicBoolean acceptorEnded = new AtomicBoolean();
        final AtomicBoolean initiatorEnded = new AtomicBoolean();
        connect(brokenProtocol(),
                (phase, connection) -> {
                    connection.onClose(closed -> acceptorEnded.set(true));
                    return (BogusListener) packet -> {
                        throw new IllegalStateException("A frame with trailing bytes is refused before "
                                + "the packet it decoded to is ever delivered.");
                    };
                },
                (phase, connection) -> {
                    connection.onClose(closed -> initiatorEnded.set(true));
                    return new PacketListener() {
                    };
                },
                MAX_FRAME_LENGTH);

        initiatorSide().send(new Bogus());

        awaitUntil(() -> acceptorEnded.get() && initiatorEnded.get());
        assertThat(acceptorEnded).isTrue();
        assertThat(initiatorEnded)
                .as("a peer that refuses a malformed frame closes, and the connection it refused ends too")
                .isTrue();
    }

    @Test
    default void aPacketSentFromTheListenerOfAnAnswerArrivesOnceTheListenerThatAnsweredHasReturned() {
        final List<String> events = new CopyOnWriteArrayList<>();
        connect(reportingProtocol(),
                (phase, connection) -> new Station(connection, events),
                (phase, connection) -> new Reporter(connection),
                MAX_FRAME_LENGTH);

        initiatorSide().send(new Login("north"));

        awaitUntil(() -> events.size() == 4);
        assertThat(events)
                .as("the reading is sent from the listener of the answer, while the accepting end is still "
                        + "inside the listener that answered; it arrives once that listener has returned, in "
                        + "the phase that listener moved to, and is not lost")
                .containsExactly("login north", "accepted sent", "now in reporting", "reading 1 -5");
    }

    // A seeded property: whatever tree of answers to answers the two ends build, every packet arrives
    // exactly once, the packets of one end arrive at the other in the order they were sent, and no
    // listener of an end starts while another listener of that end is still running. The tree is a
    // function of the seed alone, so the same seed builds the same tree at every tier.
    @ParameterizedTest
    @ValueSource(longs = {1L, 2L, 3L, 5L, 8L, 13L, 21L, 34L, 55L, 89L, 144L, 233L})
    default void answersToAnswersArriveOnceEachInSendOrderAndNeverInsideAnotherListener(final long seed) {
        final Bouncer acceptorEnd = new Bouncer(seed);
        final Bouncer initiatorEnd = new Bouncer(seed);
        connect(protocol(),
                (phase, connection) -> acceptorEnd.on(connection),
                (phase, connection) -> initiatorEnd.on(connection),
                MAX_FRAME_LENGTH);
        // One root, sent from the test thread; every later send of either end is made by a listener,
        // so this property is about answers to answers and not about sends from two threads at once.
        final int total = Bouncer.treeSize(seed, "0");

        initiatorEnd.sendRoot("0");

        awaitUntil(() -> acceptorEnd.arrived().size() + initiatorEnd.arrived().size() == total);
        final List<String> all = new ArrayList<>(acceptorEnd.arrived());
        all.addAll(initiatorEnd.arrived());
        assertThat(all).as("every packet of the tree arrives, and each once").doesNotHaveDuplicates().hasSize(total);
        assertThat(acceptorEnd.outOfOrder()).as("the accepting end received in send order").isEmpty();
        assertThat(initiatorEnd.outOfOrder()).as("the initiating end received in send order").isEmpty();
        assertThat(acceptorEnd.reentered()).as("no listener of the accepting end ran inside another").isFalse();
        assertThat(initiatorEnd.reentered()).as("no listener of the initiating end ran inside another").isFalse();
    }

    static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Greeting.class, GreetingListener.class, new GreetingCodec())
                .build();
    }

    static @NotNull ListenerFactory answering() {
        return (phase, connection) -> new Answering(connection);
    }

    static @NotNull ListenerFactory listening(final @NotNull Heard heard) {
        return (phase, connection) -> heard;
    }

    // A protocol whose one packet decodes without reading every byte its own encoding wrote, so a
    // peer refuses it with the trailing-bytes violation rather than delivering it.
    static @NotNull Protocol brokenProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, BOGUS_ID,
                        Bogus.class, BogusListener.class, new BogusCodec())
                .build();
    }

    // Two phases: the accepting end answers a login and moves on, and the initiating end moves on
    // and sends its first reading from the listener that handles the answer.
    static @NotNull Protocol reportingProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(REPORTING)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, REPORTING)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Login.class, LoginListener.class, new LoginCodec())
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Accepted.class, AcceptedListener.class, new AcceptedCodec())
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Reading.class, ReadingListener.class, new ReadingCodec())
                .build();
    }

    interface HelloListener extends PacketListener {

        void onHello(@NotNull Hello packet);
    }

    interface GreetingListener extends PacketListener {

        void onGreeting(@NotNull Greeting packet);
    }

    interface BogusListener extends PacketListener {

        void onBogus(@NotNull Bogus packet);
    }

    record Hello(@NotNull String name) implements Packet<HelloListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull HelloListener listener) {
            listener.onHello(this);
        }
    }

    record Greeting(@NotNull String name) implements Packet<GreetingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.name);
        }

        @Override
        public void handle(final @NotNull GreetingListener listener) {
            listener.onGreeting(this);
        }
    }

    // Writes two values but its own codec reads only the first one back, deliberately leaving a
    // trailing byte for PacketDispatcher's frame-fully-consumed check to catch.
    record Bogus() implements Packet<BogusListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(1);
            buffer.writeVarInt(2);
        }

        @Override
        public void handle(final @NotNull BogusListener listener) {
            listener.onBogus(this);
        }
    }

    record BogusCodec() implements Codec<Bogus> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Bogus value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Bogus decode(final @NotNull PacketBuffer buffer) {
            buffer.readVarInt();
            return new Bogus();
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

    record GreetingCodec() implements Codec<Greeting> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Greeting value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Greeting decode(final @NotNull PacketBuffer buffer) {
            return new Greeting(buffer.readString(LARGEST_NAME));
        }
    }

    interface LoginListener extends PacketListener {

        void onLogin(@NotNull Login packet);
    }

    interface AcceptedListener extends PacketListener {

        void onAccepted(@NotNull Accepted packet);
    }

    interface ReadingListener extends PacketListener {

        void onReading(@NotNull Reading packet);
    }

    record Login(@NotNull String station) implements Packet<LoginListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.station);
        }

        @Override
        public void handle(final @NotNull LoginListener listener) {
            listener.onLogin(this);
        }
    }

    record Accepted(int intervalSeconds) implements Packet<AcceptedListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.intervalSeconds);
        }

        @Override
        public void handle(final @NotNull AcceptedListener listener) {
            listener.onAccepted(this);
        }
    }

    record Reading(int sensor, int value) implements Packet<ReadingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.sensor);
            buffer.writeInt(this.value);
        }

        @Override
        public void handle(final @NotNull ReadingListener listener) {
            listener.onReading(this);
        }
    }

    record LoginCodec() implements Codec<Login> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Login value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Login decode(final @NotNull PacketBuffer buffer) {
            return new Login(buffer.readString(LARGEST_NAME));
        }
    }

    record AcceptedCodec() implements Codec<Accepted> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Accepted value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Accepted decode(final @NotNull PacketBuffer buffer) {
            return new Accepted(buffer.readVarInt());
        }
    }

    record ReadingCodec() implements Codec<Reading> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Reading value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Reading decode(final @NotNull PacketBuffer buffer) {
            return new Reading(buffer.readVarInt(), buffer.readInt());
        }
    }

    // The accepting end: answers a login, then moves to reporting, noting each step as it happens.
    final class Station implements LoginListener, ReadingListener {

        private final Connection connection;

        private final List<String> events;

        Station(final @NotNull Connection connection, final @NotNull List<String> events) {
            this.connection = connection;
            this.events = events;
        }

        @Override
        public void onLogin(final @NotNull Login packet) {
            this.events.add("login " + packet.station());
            this.connection.send(new Accepted(30));
            this.events.add("accepted sent");
            this.connection.enterPhase(REPORTING);
            this.events.add("now in " + this.connection.phase().name());
        }

        @Override
        public void onReading(final @NotNull Reading packet) {
            this.events.add("reading " + packet.sensor() + " " + packet.value());
        }
    }

    // The initiating end: moves to reporting and sends its first reading from the answer's listener.
    final class Reporter implements AcceptedListener {

        private final Connection connection;

        Reporter(final @NotNull Connection connection) {
            this.connection = connection;
        }

        @Override
        public void onAccepted(final @NotNull Accepted packet) {
            this.connection.enterPhase(REPORTING);
            this.connection.send(new Reading(1, -5));
        }
    }

    // One end of the seeded property. A packet's name is "sequence/id": the sequence counts the sends
    // of the end that sent it, and the id names its place in the tree, "0", "0.1", "0.1.0" and so on.
    // How many answers a packet gets depends on the seed and its id alone.
    final class Bouncer implements HelloListener, GreetingListener {

        private static final int MAX_DEPTH = 4;

        private final long seed;

        private final List<String> arrived = new CopyOnWriteArrayList<>();

        private final Set<String> outOfOrder = ConcurrentHashMap.newKeySet();

        private final AtomicBoolean inListener = new AtomicBoolean();

        private final AtomicBoolean reentered = new AtomicBoolean();

        private volatile Connection connection;

        private int sent;

        private int lastReceived = -1;

        Bouncer(final long seed) {
            this.seed = seed;
        }

        @NotNull Bouncer on(final @NotNull Connection connection) {
            this.connection = connection;
            return this;
        }

        static int answersTo(final long seed, final @NotNull String id) {
            if (id.chars().filter(character -> character == '.').count() >= MAX_DEPTH) {
                return 0;
            }
            return id.equals("0") ? 2 : new Random(seed * 31L + id.hashCode()).nextInt(3);
        }

        static int treeSize(final long seed, final @NotNull String id) {
            int size = 1;
            for (int child = 0; child < answersTo(seed, id); child++) {
                size += treeSize(seed, id + "." + child);
            }
            return size;
        }

        void sendRoot(final @NotNull String id) {
            send(id, true);
        }

        @NotNull List<String> arrived() {
            return List.copyOf(this.arrived);
        }

        @NotNull Set<String> outOfOrder() {
            return Set.copyOf(this.outOfOrder);
        }

        boolean reentered() {
            return this.reentered.get();
        }

        @Override
        public void onHello(final @NotNull Hello packet) {
            receive(packet.name(), false);
        }

        @Override
        public void onGreeting(final @NotNull Greeting packet) {
            receive(packet.name(), true);
        }

        private void receive(final @NotNull String name, final boolean answerWithHello) {
            if (!this.inListener.compareAndSet(false, true)) {
                this.reentered.set(true);
            }
            try {
                final int slash = name.indexOf('/');
                final int sequence = Integer.parseInt(name.substring(0, slash));
                final String id = name.substring(slash + 1);
                if (sequence <= this.lastReceived) {
                    this.outOfOrder.add(name);
                }
                this.lastReceived = sequence;
                this.arrived.add(id);
                for (int child = 0; child < answersTo(this.seed, id); child++) {
                    send(id + "." + child, answerWithHello);
                }
            } finally {
                this.inListener.set(false);
            }
        }

        private void send(final @NotNull String id, final boolean asHello) {
            final String name = this.sent++ + "/" + id;
            this.connection.send(asHello ? new Hello(name) : new Greeting(name));
        }
    }

    final class Answering implements HelloListener, GreetingListener {

        private final Connection connection;

        Answering(final @NotNull Connection connection) {
            this.connection = connection;
        }

        @Override
        public void onHello(final @NotNull Hello packet) {
            this.connection.send(new Greeting(packet.name()));
        }

        @Override
        public void onGreeting(final @NotNull Greeting packet) {
            throw new IllegalStateException("The accepting end reads no greeting.");
        }
    }

    final class Heard implements HelloListener, GreetingListener {

        private final List<String> names = new CopyOnWriteArrayList<>();

        private final AtomicReference<Thread> deliveredOn = new AtomicReference<>();

        @NotNull List<String> names() {
            return List.copyOf(this.names);
        }

        @Nullable Thread deliveredOn() {
            return this.deliveredOn.get();
        }

        @Override
        public void onHello(final @NotNull Hello packet) {
            noteDelivery(packet.name());
        }

        @Override
        public void onGreeting(final @NotNull Greeting packet) {
            noteDelivery(packet.name());
        }

        private void noteDelivery(final @NotNull String name) {
            this.deliveredOn.set(Thread.currentThread());
            this.names.add(name);
        }
    }
}
