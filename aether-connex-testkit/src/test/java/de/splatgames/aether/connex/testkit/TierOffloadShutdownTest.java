package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class TierOffloadShutdownTest {

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int GREETING_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final int WAIT_SECONDS = 120;

    private static final long DEATH_BOUND_MILLIS = 120_000L;

    private static final String OFFLOAD_PREFIX = "connex-offload-";

    @Test
    void closingTheEmbeddedTierEndsEveryOffloadThreadTheProtocolUnderTestStarted() throws Exception {
        final EmbeddedTier tier = new EmbeddedTier();
        try {
            final Ear accepting = new Ear(true);
            final Ear initiating = new Ear(false);
            tier.connect(offloadedProtocol(), answering(accepting), listening(initiating), MAX_FRAME_LENGTH);
            tier.initiatorSide().send(new Hello("ada"));

            assertBothPoolsDieWith(tier::closeTheTier, accepting, initiating);
        } finally {
            tier.closeTheTier();
        }
    }

    @Test
    void closingTheLocalTierEndsEveryOffloadThreadTheProtocolUnderTestStarted() throws Exception {
        final LocalTier tier = new LocalTier();
        try {
            final Ear accepting = new Ear(true);
            final Ear initiating = new Ear(false);
            tier.connect(offloadedProtocol(), answering(accepting), listening(initiating), MAX_FRAME_LENGTH);
            tier.initiatorSide().send(new Hello("ada"));

            assertBothPoolsDieWith(tier::closeTheTier, accepting, initiating);
        } finally {
            tier.closeTheTier();
        }
    }

    @Test
    void closingTheSocketTierEndsEveryOffloadThreadTheProtocolUnderTestStarted() throws Exception {
        final SocketTier tier = new SocketTier();
        try {
            final Ear accepting = new Ear(true);
            final Ear initiating = new Ear(false);
            tier.connect(offloadedProtocol(), answering(accepting), listening(initiating), MAX_FRAME_LENGTH);
            tier.initiatorSide().send(new Hello("ada"));

            assertBothPoolsDieWith(tier::closeTheTier, accepting, initiating);
        } finally {
            tier.closeTheTier();
        }
    }

    // Waits on the listeners' own latches rather than on the tier's awaitUntil, because a packet of
    // an offloaded phase is handled on a thread of its own at every tier and the embedded tier's wait
    // is written for delivery inside the send that produced it.
    private static void assertBothPoolsDieWith(final @NotNull Runnable shutdown,
                                               final @NotNull Ear accepting,
                                               final @NotNull Ear initiating) throws InterruptedException {
        assertThat(accepting.heard.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the accepting end's listener has to have run before the thread it ran on can be read")
                .isTrue();
        assertThat(initiating.heard.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the initiating end's listener has to have run too, so that both ends of one "
                        + "connect have a pool with a thread in it")
                .isTrue();
        final List<Thread> pools = new ArrayList<>(theOffloadPoolThatHandledFor(accepting));
        pools.addAll(theOffloadPoolThatHandledFor(initiating));

        shutdown.run();

        for (final Thread offload : pools) {
            offload.join(DEATH_BOUND_MILLIS);
        }
        assertThat(pools.stream().filter(Thread::isAlive).toList())
                .as("a pool left running after the tier closed would outlive the test that started it, "
                        + "and its threads are not daemon threads")
                .isEmpty();
    }

    private static @NotNull List<Thread> theOffloadPoolThatHandledFor(final @NotNull Ear ear) {
        final Thread handler = ear.handledOn();
        assertThat(handler)
                .as("a packet of an offloaded phase is handled off the test's own thread, at every tier")
                .isNotNull()
                .isNotSameAs(Thread.currentThread());
        assertThat(handler.getName())
                .as("it is handled on a thread of this framework's offload pool")
                .startsWith(OFFLOAD_PREFIX);
        assertThat(handler.isDaemon())
                .as("an offload thread is deliberately not a daemon thread, which is why a suite that "
                        + "leaves one running does not exit")
                .isFalse();
        final List<Thread> pool = threadsNamedWith(poolPrefixOf(handler.getName()));
        assertThat(pool)
                .as("every thread of the one pool this end started, found by the pool the delivery ran on")
                .isNotEmpty()
                .contains(handler);
        return pool;
    }

    private static @NotNull String poolPrefixOf(final @NotNull String threadName) {
        final int lastDash = threadName.lastIndexOf('-');
        assertThat(lastDash)
                .as("an offload thread is named after its pool, the pool's own number and its index: %s",
                        threadName)
                .isPositive();
        return threadName.substring(0, lastDash + 1);
    }

    private static @NotNull List<Thread> threadsNamedWith(final @NotNull String prefix) {
        final List<Thread> matching = new ArrayList<>();
        for (final Thread running : Thread.getAllStackTraces().keySet()) {
            if (running.getName().startsWith(prefix)) {
                matching.add(running);
            }
        }
        return matching;
    }

    private static @NotNull ListenerFactory answering(final @NotNull Ear ear) {
        return (phase, connection) -> ear.answeringOn(connection);
    }

    private static @NotNull ListenerFactory listening(final @NotNull Ear ear) {
        return (phase, connection) -> ear;
    }

    private static @NotNull Protocol offloadedProtocol() {
        return new PacketRegistry()
                .declarePhase(PLAY, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declareInitialPhase(PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Greeting.class, GreetingListener.class, new GreetingCodec())
                .build();
    }

    interface HelloListener extends PacketListener {

        void onHello(@NotNull Hello packet);
    }

    interface GreetingListener extends PacketListener {

        void onGreeting(@NotNull Greeting packet);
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

    private static final class Ear implements HelloListener, GreetingListener {

        private final CountDownLatch heard = new CountDownLatch(1);

        private final AtomicReference<Thread> handledOn = new AtomicReference<>();

        private final AtomicReference<Connection> answersOn = new AtomicReference<>();

        private final boolean answers;

        private Ear(final boolean answers) {
            this.answers = answers;
        }

        private @NotNull Ear answeringOn(final @NotNull Connection connection) {
            this.answersOn.set(connection);
            return this;
        }

        private @Nullable Thread handledOn() {
            return this.handledOn.get();
        }

        @Override
        public void onHello(final @NotNull Hello packet) {
            this.handledOn.set(Thread.currentThread());
            final Connection answering = this.answersOn.get();
            if (this.answers && answering != null) {
                answering.send(new Greeting(packet.name()));
            }
            this.heard.countDown();
        }

        @Override
        public void onGreeting(final @NotNull Greeting packet) {
            this.handledOn.set(Thread.currentThread());
            this.heard.countDown();
        }
    }

    private static final class LocalTier extends LocalProtocolTest {
    }

    private static final class SocketTier extends SocketProtocolTest {
    }

    private static final class EmbeddedTier extends EmbeddedProtocolTest {
    }
}
