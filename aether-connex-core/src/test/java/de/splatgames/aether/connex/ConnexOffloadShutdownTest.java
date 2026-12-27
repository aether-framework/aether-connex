package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.Future;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.BindException;
import java.net.ConnectException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnexOffloadShutdownTest {

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int GREETING_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final int WAIT_SECONDS = 120;

    private static final long DEATH_BOUND_MILLIS = 120_000L;

    private static final long BASELINE_BOUND_MILLIS = 120_000L;

    private static final long RECHECK_MILLIS = 25L;

    private static final String OFFLOAD_PREFIX = "connex-offload-";

    @Test
    void closingTheServerEndsEveryOffloadThreadTheServerStarted() throws Exception {
        final Ear accepting = new Ear(true);
        final Connex.Server server = Connex.server(offloadedProtocol(), ephemeral(), MAX_FRAME_LENGTH,
                (phase, connection) -> accepting.answeringOn(connection));
        final Ear initiating = new Ear(false);
        final Connection client = Connex.client(offloadedProtocol(), server.localAddress(), MAX_FRAME_LENGTH,
                (phase, connection) -> initiating);
        try {
            client.send(new Hello("ada"));
            assertThat(accepting.heard.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the server's listener has to have run before the thread it ran on can be read")
                    .isTrue();
            final List<Thread> pool = theOffloadPoolThatHandledFor(accepting);

            server.close();

            assertEveryThreadDies(pool, "the server was closed");
        } finally {
            client.close();
            server.close();
        }
    }

    @Test
    void closingTheClientConnectionEndsEveryOffloadThreadTheClientStarted() throws Exception {
        final Ear accepting = new Ear(true);
        final Connex.Server server = Connex.server(offloadedProtocol(), ephemeral(), MAX_FRAME_LENGTH,
                (phase, connection) -> accepting.answeringOn(connection));
        final Ear initiating = new Ear(false);
        final Connection client = Connex.client(offloadedProtocol(), server.localAddress(), MAX_FRAME_LENGTH,
                (phase, connection) -> initiating);
        try {
            client.send(new Hello("ada"));
            assertThat(initiating.heard.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the answer has to have reached the client's listener before the thread it ran "
                            + "on can be read")
                    .isTrue();
            final List<Thread> pool = theOffloadPoolThatHandledFor(initiating);

            client.close();

            assertEveryThreadDies(pool, "the connection the client call handed back was closed");
        } finally {
            client.close();
            server.close();
        }
    }

    @Test
    void closingAClientStartsNoOffloadThreadBeyondTheOneItsConnectionUsed() throws Exception {
        final Ear accepting = new Ear(true);
        final Connex.Server server = Connex.server(offloadedProtocol(), ephemeral(), MAX_FRAME_LENGTH,
                (phase, connection) -> accepting.answeringOn(connection));
        final Ear initiating = new Ear(false);
        final Connection client = Connex.client(offloadedProtocol(), server.localAddress(), MAX_FRAME_LENGTH,
                (phase, connection) -> initiating);
        try {
            client.send(new Hello("ada"));
            assertThat(initiating.heard.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the answer has to have reached the client's listener before its pool has a thread")
                    .isTrue();
            final Thread handler = Objects.requireNonNull(initiating.handledOn());
            final String poolPrefix = poolPrefixOf(handler.getName());

            client.close();

            // Every thread of the client's pool that is seen alive at any moment until the one that
            // ran the listener has ended. A pool sized for more than one connection, stopped with a
            // quiet period, starts all of its remaining threads for that period, and they are seen here.
            // The thread that ran the listener belongs to the pool in any case, also when it has
            // already ended before the first look below.
            final Set<String> seen = new HashSet<>();
            seen.add(handler.getName());
            final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DEATH_BOUND_MILLIS);
            do {
                for (final Thread running : threadsNamedWith(poolPrefix)) {
                    seen.add(running.getName());
                }
                handler.join(RECHECK_MILLIS);
            } while (handler.isAlive() && System.nanoTime() < deadline);
            for (final Thread running : threadsNamedWith(poolPrefix)) {
                seen.add(running.getName());
            }

            assertThat(handler.isAlive())
                    .as("the offload thread of the client ended after its connection was closed")
                    .isFalse();
            assertThat(seen)
                    .as("a client has one connection, so its pool has one thread, and closing it starts no other")
                    .containsExactly(handler.getName());
            assertThat(threadsNamedWith(poolPrefix).stream().filter(Thread::isAlive).toList())
                    .as("no thread of the client's pool is left once the one it used has ended")
                    .isEmpty();
        } finally {
            client.close();
            server.close();
        }
    }

    @Test
    void aWholeFacadeLifecycleOverAnOffloadedPhaseLeavesNoNonDaemonThreadNothingCanStop() throws Exception {
        final Set<Thread> baseline = liveNonDaemonThreads();

        final Ear accepting = new Ear(true);
        final Connex.Server server = Connex.server(offloadedProtocol(), ephemeral(), MAX_FRAME_LENGTH,
                (phase, connection) -> accepting.answeringOn(connection));
        final Ear initiating = new Ear(false);
        final Connection client = Connex.client(offloadedProtocol(), server.localAddress(), MAX_FRAME_LENGTH,
                (phase, connection) -> initiating);
        try {
            client.send(new Hello("ada"));
            assertThat(initiating.heard.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("both ends have to have handled a packet of the offloaded phase before either "
                            + "pool has a thread at all")
                    .isTrue();
            final Set<Thread> started = liveNonDaemonThreads();
            started.removeAll(baseline);

            assertThat(started)
                    .as("the facade started non-daemon threads of its own - the loops it opened and the "
                            + "pools the offloaded phase is handled on - which is what makes stopping "
                            + "them worth asserting about")
                    .isNotEmpty()
                    .contains(Objects.requireNonNull(accepting.handledOn()),
                            Objects.requireNonNull(initiating.handledOn()));
            // An event loop thread is also non-daemon and also in started, so contains(...) above
            // does not by itself prove an offload pool ever existed - only that the phase was
            // handled somewhere. This is what actually anchors the test to the offload path rather
            // than to DispatchMode.EVENT_LOOP's own threads.
            assertThat(accepting.handledOn().getName())
                    .as("the accepting end's packet was handled on a thread of this framework's "
                            + "offload pool, not on an event loop thread")
                    .startsWith(OFFLOAD_PREFIX);
            assertThat(initiating.handledOn().getName())
                    .as("the initiating end's packet was handled on a thread of this framework's "
                            + "offload pool, not on an event loop thread")
                    .startsWith(OFFLOAD_PREFIX);
        } finally {
            client.close();
            server.close();
        }

        assertThat(nonDaemonThreadsOutside(baseline))
                .as("closing what each call handed back is the whole of stopping what the facade "
                        + "started; a non-daemon thread still running here is one no published API "
                        + "stopped, and this virtual machine would not exit")
                .isEmpty();
    }

    @Test
    void aConnectionInstalledWhileTheOffloadPoolIsBeingStoppedLeavesNoNonDaemonThreadNothingCanStop()
            throws Exception {
        // The same proof as the lifecycle test above, over the interleaving this unit is about: one
        // thread installs a connection and lets a packet of an offloaded phase arrive on it, another
        // asks the same instance to stop its pool, and both are released from one barrier. A
        // shutdown that finds a pool nobody has used answers already-done without touching it, so an
        // install handed a thread of that pool at the same instant starts a non-daemon thread no
        // published call can reach afterwards. This is what Server.close() racing an accept reaches
        // through: that call closes the connections it read into a snapshot, and its own javadoc
        // already says a connection accepted after that read is not among them.
        //
        // Driven here at the dispatcher/ConnexChannel level rather than through Connex.Server.close()
        // racing a real accept, and not because the client would be refused at the TCP level once the
        // listening socket stops accepting - it measurably is not: racing Server.close() against a
        // concurrent connect, in sixty rounds, not one client saw a refused handshake, because the
        // listening socket's own close is asynchronous and does not run ahead of an accept already in
        // flight. What actually makes that shape unable to reach the install()-during-shutdown race is
        // Connex.Server.giveBackTheThreads(): it shuts the offload pool down and the event loop group
        // down in the same finally, with a quiet period short enough that the child event loops have
        // usually already terminated by the time the boss loop gets to processing an accept that raced
        // the close, so Netty force-closes the freshly accepted channel before ConnexChannel.install()
        // is ever called on it - there is no install to race against. That is a property of how short
        // the quiet period this class currently passes is, not of anything TCP does, and a later unit
        // that widens it would reopen this exact path at the facade level with nothing here watching
        // for it.
        final int rounds = 200;
        final Protocol protocol = offloadedProtocol();
        final Set<Thread> baseline = liveNonDaemonThreads();
        final ExecutorService drivers = Executors.newFixedThreadPool(2);
        final List<Future<?>> shutdowns = new ArrayList<>();
        int roundsHandledOffThePool = 0;
        try {
            for (int round = 0; round < rounds; round++) {
                final ConnexChannel connex =
                        ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
                final EmbeddedChannel channel = new EmbeddedChannel();
                final Ear ear = new Ear(false);
                final CyclicBarrier barrier = new CyclicBarrier(2);
                final java.util.concurrent.Future<Thread> installing =
                        drivers.submit(() -> installAndLetAPacketArrive(connex, channel, ear, barrier));
                final java.util.concurrent.Future<Future<?>> stopping =
                        drivers.submit(() -> stopFromTheBarrier(connex, barrier));
                final Thread handledOn = installing.get(WAIT_SECONDS, TimeUnit.SECONDS);
                shutdowns.add(stopping.get(WAIT_SECONDS, TimeUnit.SECONDS));
                if (!handledOn.getName().startsWith(OFFLOAD_PREFIX)) {
                    roundsHandledOffThePool++;
                }
                channel.finishAndReleaseAll();
            }

            for (final Future<?> shutdown : shutdowns) {
                assertThat(shutdown.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            }
        } finally {
            drivers.shutdown();
        }

        // Asserted before the anti-vacuity count below on purpose: a reverted fix that leaks a thread
        // on some rounds and never reaches the degrade path on others fails a count assertion reached
        // first with a message about vacuity that has nothing to do with the leak, and the leak itself
        // is never checked. Leak first, so a regression here is reported as the leak it is.
        assertThat(nonDaemonThreadsOutside(baseline))
                .as("every round was either handled without a pool thread or stopped by the shutdown "
                        + "it raced; a non-daemon thread still running here is one no published API "
                        + "stopped, and this virtual machine would not exit")
                .isEmpty();
        assertThat(roundsHandledOffThePool)
                .as("the rounds whose install found the pool already stopping and handled the "
                        + "packet on the channel's own event loop - which for an embedded channel "
                        + "is the thread driving it - rather than taking a thread of a pool "
                        + "nothing would have stopped; a run reaching none of them would say "
                        + "nothing about this interleaving")
                .isPositive();
    }

    private static @NotNull Thread installAndLetAPacketArrive(final @NotNull ConnexChannel connex,
                                                              final @NotNull EmbeddedChannel channel,
                                                              final @NotNull Ear ear,
                                                              final @NotNull CyclicBarrier barrier)
            throws Exception {
        barrier.await(WAIT_SECONDS, TimeUnit.SECONDS);
        connex.install(channel, (phase, connection) -> ear);
        channel.writeInbound(framedHello());
        assertThat(ear.heard.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the packet has to have been handled before the thread that handled it can be read")
                .isTrue();
        return Objects.requireNonNull(ear.handledOn());
    }

    private static @NotNull Future<?> stopFromTheBarrier(final @NotNull ConnexChannel connex,
                                                         final @NotNull CyclicBarrier barrier) throws Exception {
        barrier.await(WAIT_SECONDS, TimeUnit.SECONDS);
        return connex.shutdownOffloadedDelivery();
    }

    // Direct rather than heap: this frame is handed to a pipeline that owns it afterwards, and
    // Netty's leak detector never sees an unpooled heap buffer at any detection level.
    private static @NotNull ByteBuf framedHello() {
        final ByteBuf payload = Unpooled.directBuffer();
        final PacketBuffer body = PacketBuffer.wrapping(payload);
        body.writeVarInt(HELLO_ID);
        body.writeString("ada");
        final ByteBuf frame = Unpooled.directBuffer();
        PacketBuffer.wrapping(frame).writeVarInt(payload.readableBytes());
        frame.writeBytes(payload);
        payload.release();
        return frame;
    }

    // Reviewer finding 1: shutdownOffloadedDelivery() is called on the failure paths of
    // Connex.server(...) and Connex.client(...), and on Server.close() when nothing was ever
    // accepted, even though no connection of these ever handed a packet to the offload pool.
    // OrderedOffloadDispatcher.shutdownGracefully() used to delegate straight to
    // EventExecutorGroup.shutdownGracefully(), which starts every one of a still-untouched group's
    // children just to run their termination loop - so asking an unused pool to shut down used to
    // start every thread it was sized for, on the machine's own processor count, instead of none.
    // These three tests pin the three call sites the reviewer measured directly against the pool
    // size, so a regression here is caught without needing the reviewer's own instrumentation.

    @Test
    void serverFailingToBindStartsNoOffloadThread() throws Exception {
        final List<Thread> before = threadsNamedWith(OFFLOAD_PREFIX);
        try (ServerSocket occupying = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final InetSocketAddress occupied =
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), occupying.getLocalPort());

            assertThatThrownBy(() -> Connex.server(offloadedProtocol(), occupied, MAX_FRAME_LENGTH,
                    (phase, connection) -> new Ear(true)))
                    .isInstanceOf(BindException.class);
        }

        final List<Thread> after = threadsNamedWith(OFFLOAD_PREFIX);
        after.removeAll(before);
        assertThat(after)
                .as("a server that never bound never accepted a connection and never handed a "
                        + "packet to its offload pool, so the failure path's own cleanup must not "
                        + "start that pool's threads")
                .isEmpty();
    }

    @Test
    void clientFailingToConnectStartsNoOffloadThread() throws Exception {
        final List<Thread> before = threadsNamedWith(OFFLOAD_PREFIX);
        final InetSocketAddress refusing;
        try (ServerSocket freed = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            refusing = new InetSocketAddress(InetAddress.getLoopbackAddress(), freed.getLocalPort());
        }
        // The port above is closed again the instant the try-with-resources block ends, and nothing
        // is listening on it any more: a connect against it on the loopback interface is refused
        // immediately rather than timing out.

        assertThatThrownBy(() -> Connex.client(offloadedProtocol(), refusing, MAX_FRAME_LENGTH,
                (phase, connection) -> new Ear(false)))
                .isInstanceOf(ConnectException.class);

        final List<Thread> after = threadsNamedWith(OFFLOAD_PREFIX);
        after.removeAll(before);
        assertThat(after)
                .as("a client that never connected never installed a connection and never handed a "
                        + "packet to its offload pool, so the failure path's own cleanup must not "
                        + "start that pool's threads")
                .isEmpty();
    }

    @Test
    void serverClosedHavingAcceptedNothingStartsNoOffloadThread() throws Exception {
        final List<Thread> before = threadsNamedWith(OFFLOAD_PREFIX);

        final Connex.Server server = Connex.server(offloadedProtocol(), ephemeral(), MAX_FRAME_LENGTH,
                (phase, connection) -> new Ear(true));
        server.close();

        final List<Thread> after = threadsNamedWith(OFFLOAD_PREFIX);
        after.removeAll(before);
        assertThat(after)
                .as("a server that accepted nothing before it was closed never handed a packet to "
                        + "its offload pool, so closing it must not start that pool's threads")
                .isEmpty();
    }

    @Test
    void aReconnectLoopAgainstAPeerThatIsDownAccumulatesNoOffloadThread() throws Exception {
        // The amplification the reviewer measured: an ordinary reconnect loop against a peer that is
        // down, forty attempts, each one taking the client failure path above. Without the fix, each
        // attempt starts a whole pool's worth of threads that never stop before the next attempt
        // starts its own; this bounds the total rather than one attempt's own count.
        final int attempts = 40;
        final List<Thread> before = threadsNamedWith(OFFLOAD_PREFIX);
        final InetSocketAddress refusing;
        try (ServerSocket freed = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            refusing = new InetSocketAddress(InetAddress.getLoopbackAddress(), freed.getLocalPort());
        }

        for (int attempt = 0; attempt < attempts; attempt++) {
            try {
                Connex.client(offloadedProtocol(), refusing, MAX_FRAME_LENGTH,
                        (phase, connection) -> new Ear(false));
            } catch (final IOException refused) {
                // Expected: nothing is listening on the port any more.
            }
        }

        final List<Thread> after = threadsNamedWith(OFFLOAD_PREFIX);
        after.removeAll(before);
        assertThat(after)
                .as("forty failed connect attempts against a peer that never accepted any of them "
                        + "must not accumulate a single offload thread")
                .isEmpty();
    }

    private static @NotNull List<Thread> theOffloadPoolThatHandledFor(final @NotNull Ear ear) {
        final Thread handler = ear.handledOn();
        assertThat(handler)
                .as("a packet of an offloaded phase is handled off the event loop and off the test's "
                        + "own thread")
                .isNotNull()
                .isNotSameAs(Thread.currentThread());
        assertThat(handler.getName())
                .as("it is handled on a thread of this framework's offload pool")
                .startsWith(OFFLOAD_PREFIX);
        assertThat(handler.isDaemon())
                .as("an offload thread is deliberately not a daemon thread, which is why a virtual "
                        + "machine cannot exit while one of them is still running")
                .isFalse();
        final List<Thread> pool = threadsNamedWith(poolPrefixOf(handler.getName()));
        assertThat(pool)
                .as("every thread of the one pool this end started, found by the pool the delivery ran on")
                .isNotEmpty()
                .contains(handler);
        return pool;
    }

    private static void assertEveryThreadDies(final @NotNull List<Thread> pool, final @NotNull String what)
            throws InterruptedException {
        for (final Thread offload : pool) {
            offload.join(DEATH_BOUND_MILLIS);
        }
        assertThat(pool.stream().filter(Thread::isAlive).toList())
                .as("every offload thread had ended once %s, and until it does the process it runs in "
                        + "cannot exit", what)
                .isEmpty();
    }

    private static @NotNull List<Thread> nonDaemonThreadsOutside(final @NotNull Set<Thread> baseline)
            throws InterruptedException {
        // A close is asynchronous and a graceful pool shutdown sits through a quiet period, so this
        // polls to a bound rather than looking once: what it reports is what is left when the bound
        // has passed, not what happened to be running the instant the last close returned.
        final long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BASELINE_BOUND_MILLIS);
        List<Thread> left;
        do {
            final Set<Thread> now = liveNonDaemonThreads();
            now.removeAll(baseline);
            left = List.copyOf(now);
            if (left.isEmpty()) {
                return left;
            }
            Thread.sleep(RECHECK_MILLIS);
        } while (System.nanoTime() < deadline);
        return left;
    }

    private static @NotNull Set<Thread> liveNonDaemonThreads() {
        final Set<Thread> alive = new HashSet<>();
        for (final Thread running : Thread.getAllStackTraces().keySet()) {
            if (running.isAlive() && !running.isDaemon()) {
                alive.add(running);
            }
        }
        return alive;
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

    private static @NotNull InetSocketAddress ephemeral() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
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
}
