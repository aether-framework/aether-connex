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

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

interface GreetingConversation {

    PhaseId LOGIN = PhaseId.of("login");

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
