package de.splatgames.aether.connex;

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
import io.netty.bootstrap.Bootstrap;
import io.netty.channel.Channel;
import io.netty.channel.ChannelException;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.channels.UnresolvedAddressException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ConnexTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final int HELLO_ID = 0x00;

    private static final int GREETING_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int LARGEST_NAME = 64;

    private static final int WAIT_SECONDS = 120;

    // The drain waits two seconds; the rest is room for a timer that fires a little early.
    private static final long ALMOST_THE_DRAIN_BOUND_MILLIS = 1_900L;

    private static final int CONNECT_TIMEOUT_MILLIS = 120_000;

    // One more than the largest length the wire format's three-byte length prefix can spell, so
    // ConnexChannel.forProtocol refuses it and the address is never reached.
    private static final int UNSPELLABLE_FRAME_LENGTH = 2_097_152;

    private static final String TRIGGER = "go";

    private static final int BURST = 8;

    private static final Codec<Hello> HELLO_CODEC = new HelloCodec();

    private static final Codec<Greeting> GREETING_CODEC = new GreetingCodec();

    @Test
    void aServerAndAClientBuiltWithTheSameProtocolExchangeAPacketOverAnEphemeralPort() throws Exception {
        final Pair pair = connectedPair(0);
        try {
            assertThat(pair.server().localAddress().getPort())
                    .as("the server was asked for port zero and reports the port it actually bound")
                    .isNotZero();

            pair.client().send(new Hello(TRIGGER));

            assertThat(pair.initiator().awaitAtLeast(1))
                    .as("the server decoded the hello, its listener answered on the connection the "
                            + "facade handed it, and the client decoded the answer")
                    .containsExactly(TRIGGER);
        } finally {
            pair.close();
        }
    }

    @Test
    void aFrameLimitLargerThanALengthPrefixCanSpellIsRefusedBeforeTheAddressIsBound() throws Exception {
        // Already listening, so a call that reached the bind would fail with a BindException rather
        // than with the refusal asserted below.
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final InetSocketAddress taken =
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), occupied.getLocalPort());

            assertThatThrownBy(() -> Connex.server(protocol(), taken, UNSPELLABLE_FRAME_LENGTH, acceptor()))
                    .as("a frame limit out of range is a mistake the call reports before it opens "
                            + "anything, and the occupied address proves nothing was bound")
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("three-byte VarInt");
        }
    }

    @Test
    void aMissingListenerFactoryIsRefusedBeforeTheAddressIsBound() throws Exception {
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final InetSocketAddress taken =
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), occupied.getLocalPort());

            assertThatThrownBy(() -> Connex.server(protocol(), taken, MAX_FRAME_LENGTH, null))
                    .as("a factory is only asked once a connection arrives, so a missing one has to "
                            + "be refused at the call rather than discovered per connection")
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("listeners");
        }
    }

    @Test
    void aPortAlreadyBoundFailsWithBindExceptionRatherThanAnythingAboutChannelRegistration()
            throws Exception {
        try (ServerSocket occupied = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final InetSocketAddress taken =
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), occupied.getLocalPort());

            assertThatThrownBy(() -> Connex.server(protocol(), taken, MAX_FRAME_LENGTH, acceptor()))
                    .as("the channel this failure reports on was actually registered before the bind "
                            + "was attempted, so this is the ordinary channel this class always could "
                            + "close - a different case from the one below, where no channel was ever "
                            + "registered at all")
                    .isInstanceOf(BindException.class);
        }
    }

    @Test
    void aChannelThatCouldNotBeCreatedIsNotClosedAndTheRealCauseSurvivesRatherThanBeingReplaced()
            throws Exception {
        final SocketException tooManyOpenFiles = new SocketException("Too many open files");
        final ChannelException failedToOpenASocket =
                new ChannelException("Failed to open a socket", tooManyOpenFiles);
        final EventLoopGroup group = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        try {
            final Bootstrap broken = new Bootstrap()
                    .group(group)
                    .channelFactory(() -> {
                        throw failedToOpenASocket;
                    })
                    .handler(new ChannelInitializer<Channel>() {
                        @Override
                        protected void initChannel(final Channel connecting) {
                        }
                    });
            // A channelFactory that throws is exactly what Netty's own initAndRegister produces when
            // a real socket cannot be created (e.g. SocketException("Too many open files") under
            // ulimit -n): the returned future carries a channel that was never registered, and
            // completed's own contract is what is under test here rather than any real exhaustion.
            final ChannelFuture neverRegistered = broken.connect(new InetSocketAddress("localhost", 1));

            assertThatThrownBy(() -> Connex.completed(neverRegistered, "The peer could not be reached."))
                    .as("closing a channel that was never registered throws its own "
                            + "IllegalStateException and would have destroyed the real cause; the "
                            + "real cause has to reach the caller instead")
                    .isInstanceOf(IOException.class)
                    .hasMessage("Failed to open a socket")
                    .cause()
                    .isSameAs(failedToOpenASocket);
        } finally {
            group.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS);
        }
    }

    @Test
    void anUnresolvedAddressFailsAsAnIOExceptionNamingTheAddressRatherThanABareUnresolvedAddressException() {
        final InetSocketAddress unresolved = InetSocketAddress.createUnresolved("nowhere.invalid", 1234);

        assertThatThrownBy(() -> Connex.server(protocol(), unresolved, MAX_FRAME_LENGTH, acceptor()))
                .as("an unresolved address's own getMessage() is null and names neither the address "
                        + "nor the operation, so the report this class built for exactly that case has "
                        + "to carry both instead of a bare UnresolvedAddressException")
                .isInstanceOf(IOException.class)
                .hasMessageContaining(unresolved.toString())
                .cause()
                .isInstanceOf(UnresolvedAddressException.class);
    }

    @Test
    void aFrameLimitLargerThanALengthPrefixCanSpellIsRefusedByTheClientCallBeforeAnyConnectionIsAttempted()
            throws Exception {
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final InetSocketAddress address =
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), listening.getLocalPort());

            assertThatThrownBy(() -> Connex.client(protocol(), address, UNSPELLABLE_FRAME_LENGTH, acceptor()))
                    .as("a frame limit out of range is a mistake the call reports before it connects "
                            + "anything")
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("three-byte VarInt");

            listening.setSoTimeout((int) TimeUnit.SECONDS.toMillis(1));
            assertThatThrownBy(listening::accept)
                    .as("the client's own ordering has the same argument checks the server proves "
                            + "before it connects, so the listening peer never sees an attempt")
                    .isInstanceOf(java.net.SocketTimeoutException.class);
        }
    }

    @Test
    void aMissingListenerFactoryIsRefusedByTheClientCallBeforeAnyConnectionIsAttempted() throws Exception {
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            final InetSocketAddress address =
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), listening.getLocalPort());

            assertThatThrownBy(() -> Connex.client(protocol(), address, MAX_FRAME_LENGTH, null))
                    .as("a missing factory is refused at the call rather than discovered once "
                            + "connected")
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("listeners");

            listening.setSoTimeout((int) TimeUnit.SECONDS.toMillis(1));
            assertThatThrownBy(listening::accept)
                    .as("the client's own ordering has the same argument checks the server proves "
                            + "before it connects, so the listening peer never sees an attempt")
                    .isInstanceOf(java.net.SocketTimeoutException.class);
        }
    }

    @Test
    void aListenerFactoryThatThrowsClosesTheConnectionItArrivedWithAndLeavesTheServerListening()
            throws Exception {
        final Connex.Server server = Connex.server(protocol(), ephemeral(), MAX_FRAME_LENGTH,
                (phase, connection) -> {
                    throw new IllegalStateException("No listener for phase " + phase.name() + ".");
                });
        try {
            assertThat(server.localAddress().getPort())
                    .as("the bind succeeded although no connection this server accepts can be served")
                    .isNotZero();

            assertThat(readsEndOfStreamFrom(server))
                    .as("a factory that throws is found when a connection arrives, and it closes "
                            + "that connection")
                    .isTrue();
            assertThat(readsEndOfStreamFrom(server))
                    .as("the refusal belongs to one connection, so the server is still accepting")
                    .isTrue();
        } finally {
            server.close();
        }
    }

    @Test
    void aListenerFactoryThatThrowsIsReportedByTheClientCallThatAskedIt() throws Exception {
        final Pair pair = connectedPair(0);
        try {
            assertThatThrownBy(() -> Connex.client(protocol(), pair.server().localAddress(),
                    MAX_FRAME_LENGTH, (phase, connection) -> {
                        throw new IllegalStateException("No listener for phase " + phase.name() + ".");
                    }))
                    .as("a client installs the connection it was asked for, so the refusal reaches "
                            + "the caller instead of only a log")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("No listener for phase login");
        } finally {
            pair.close();
        }
    }

    @Test
    void aSendFromOutsideTheEventLoopIsOrderedAgainstOneFromInsideItOnAFacadeBuiltConnection()
            throws Exception {
        // ConnexChannel already proves this guarantee; what is proven here is that a connection
        // reached through Connex's own entry points still has it, rather than a second queue or a
        // second thread the facade added on the way. The listener holds the event loop until the
        // test thread's sends have returned, so its own burst is made after them and has to leave
        // after them: an on-loop send does not overtake an off-loop send that returned before it.
        final Pair pair = connectedPair(BURST);
        try {
            pair.client().send(new Hello(TRIGGER));
            assertThat(pair.initiator().awaitGreeting())
                    .as("the burst is sent from the listener, which runs on the connection's own "
                            + "event loop, so the test thread has to wait until it is running")
                    .isTrue();
            final List<String> expected = new ArrayList<>();
            expected.add(TRIGGER);
            for (int index = 0; index < BURST; index++) {
                final String name = "outside-" + index;
                expected.add(name);
                pair.client().send(new Hello(name));
            }
            pair.initiator().outsideSendsReturned.countDown();
            for (int index = 0; index < BURST; index++) {
                expected.add("inside-" + index);
            }

            assertThat(pair.serverHeard(expected.size()))
                    .as("the sends made from outside the event loop returned before the listener made "
                            + "its own, so they leave first, in the order they returned, and the "
                            + "listener's burst follows in its own order")
                    .isEqualTo(expected);
        } finally {
            pair.close();
        }
    }

    @Test
    void closingAFacadeBuiltConnectionTwiceIsNotAnErrorAndRunsItsCloseListenersOnce() throws Exception {
        // The same reason as the ordering test above: the guarantee is ConnexChannel's, and what is
        // proven here is that the facade hands it on.
        final Pair pair = connectedPair(0);
        try {
            final AtomicInteger runs = new AtomicInteger();
            final CountDownLatch ended = new CountDownLatch(1);
            pair.client().onClose(closed -> runs.incrementAndGet());
            pair.client().onClose(closed -> ended.countDown());

            pair.client().close();
            pair.client().close();

            assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(runs.get())
                    .as("the second close is not an error and does not run a listener again")
                    .isEqualTo(1);
        } finally {
            pair.close();
        }
    }

    @Test
    void aPacketHandedToSendBeforeCloseIsWrittenByAFacadeBuiltConnection() throws Exception {
        // And again the same: the close drain is ConnexChannel's, and this is the proof that it
        // reaches a user who never named ConnexChannel.
        final Pair pair = connectedPair(0);
        try {
            pair.client().send(new Hello("goodbye"));
            pair.client().close();

            assertThat(pair.serverHeard(1))
                    .as("Netty's own close fails whatever has not left rather than waiting for it, "
                            + "so a facade that closed the channel itself would drop this packet")
                    .containsExactly("goodbye");
        } finally {
            pair.close();
        }
    }

    @Test
    void theConnectionAFacadeBuiltIsTheExactInstalledConnectionConnexChannelBuiltSoItsCloseDrainIsUnchanged()
            throws Exception {
        final Pair pair = connectedPair(0);
        try {
            assertThat(pair.client().getClass().getName())
                    .as("the two-second drain and the bound on it were picked inside ConnexChannel's "
                            + "own InstalledConnection, and they reach a user unchanged only because "
                            + "the facade hands that exact type on rather than wrapping it, or some "
                            + "other nested type with no drain of its own, in one of its own - merely "
                            + "sharing ConnexChannel as an enclosing class would not rule the latter out")
                    .isEqualTo(ConnexChannel.class.getName() + "$InstalledConnection");
        } finally {
            pair.close();
        }
    }

    @Test
    void aPacketHandedToSendBeforeCloseKeepsAFacadeBuiltConnectionOpenForRoughlyTwoSecondsWhenThePeerNeverReads()
            throws Exception {
        // aPacketHandedToSendBeforeCloseIsWrittenByAFacadeBuiltConnection proves delivery, but its
        // loopback write completes inline, so pending.isDone() is already true by the time close()
        // runs and the whole drain-and-deadline machinery could be deleted without that test noticing.
        // This drives the input that actually needs the deadline: a peer that never reads, enough
        // writes to fill the send buffers so the last one is genuinely still pending, then close().
        final int burst = 100_000;
        final int tinyReceiveBuffer = 1024;
        final String payload = "x".repeat(LARGEST_NAME - 1);

        try (ServerSocket listening = new ServerSocket()) {
            // Set before bind: java.net.ServerSocket documents this as the value every socket
            // accepted from this one inherits, which is what starves the sender's write far sooner
            // than the platform's own default would, without the burst below having to be enormous.
            listening.setReceiveBufferSize(tinyReceiveBuffer);
            listening.bind(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 1);
            final InetSocketAddress address =
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), listening.getLocalPort());
            final AtomicReference<Socket> accepted = new AtomicReference<>();
            final CountDownLatch peerAccepted = new CountDownLatch(1);
            Thread.ofPlatform().daemon(true).start(() -> {
                try {
                    final Socket socket = listening.accept();
                    accepted.set(socket);
                    peerAccepted.countDown();
                    // Accepted and never read from again: the point of this peer is that it stops
                    // reading, so whatever this connection writes has nowhere left to go once the
                    // send buffers are full.
                    Thread.sleep(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
                } catch (final IOException | InterruptedException ignored) {
                    // The test's own cleanup closes the socket, which ends this thread either way.
                }
            });

            // The burst leaves more waiting than the default limit for waiting bytes, which would
            // close the connection with AC4014 before close() is asked for; this test is about the
            // drain bound, so it names a limit the burst stays under.
            final Connection client = Connex.client(protocol(), address, MAX_FRAME_LENGTH,
                    64L * 1024 * 1024, acceptor());
            try {
                assertThat(peerAccepted.await(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the peer must have accepted before the burst below can fill its buffers")
                        .isTrue();
                for (int index = 0; index < burst; index++) {
                    client.send(new Hello(payload));
                }

                // The moment of the close is taken where it happens rather than by waiting a fixed time
                // for it, so a machine too busy to wake this thread cannot change the answer.
                final AtomicLong endedAt = new AtomicLong();
                final CountDownLatch ended = new CountDownLatch(1);
                client.onClose(closed -> {
                    endedAt.set(System.nanoTime());
                    ended.countDown();
                });
                final long closeAskedAt = System.nanoTime();
                client.close();

                assertThat(ended.await(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the drain bound - picked and documented inside ConnexChannel - eventually "
                                + "forces the close even though the peer never read a byte of it")
                        .isTrue();
                assertThat(TimeUnit.NANOSECONDS.toMillis(endedAt.get() - closeAskedAt))
                        .as("a peer that never reads leaves the last write genuinely pending, so the "
                                + "connection must not close before the drain bound is reached")
                        .isGreaterThanOrEqualTo(ALMOST_THE_DRAIN_BOUND_MILLIS);
            } finally {
                client.close();
                final Socket socket = accepted.get();
                if (socket != null) {
                    socket.close();
                }
            }
        }
    }

    @Test
    void serverCloseDoesNotForceCloseAcceptedConnectionsBeforeTheirOwnDrainHasHadAChanceToRun()
            throws Exception {
        // Server.close() shuts its event loop group down with a zero-length quiet period, which by
        // itself would let the group force-close every still-registered connection the moment close()
        // reached it - exactly the failure Connection#close()'s own two-second drain exists to avoid,
        // one class after the same class promised it. This drives it from the accepted side: a packet
        // the accepted connection was handed to send, before Server#close() forces its group down.
        final Pair pair = connectedPair(0);
        try {
            assertThat(pair.accepted().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the server must have accepted the connection before its own connection can "
                            + "be sent through or closed")
                    .isTrue();
            final Connection acceptorSide = pair.acceptor().get().connection;
            final CountDownLatch acceptorEnded = new CountDownLatch(1);
            acceptorSide.onClose(closed -> acceptorEnded.countDown());

            acceptorSide.send(new Greeting("goodbye"));
            pair.server().close();

            assertThat(pair.initiator().awaitAtLeast(1))
                    .as("the accepted connection must have drained the packet already handed to it "
                            + "before the server's own shutdown was allowed to force it closed")
                    .containsExactly("goodbye");
            assertThat(acceptorEnded.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the accepted connection does end once its own close (or drain bound) runs")
                    .isTrue();
        } finally {
            pair.close();
        }
    }

    private static boolean readsEndOfStreamFrom(final @NotNull Connex.Server server) throws IOException {
        try (Socket peer = new Socket()) {
            peer.connect(server.localAddress(), CONNECT_TIMEOUT_MILLIS);
            peer.setSoTimeout(WAIT_SECONDS * 1000);
            return peer.getInputStream().read() == -1;
        }
    }

    private Pair connectedPair(final int burst) throws IOException, InterruptedException {
        final AtomicReference<Acceptor> acceptor = new AtomicReference<>();
        final CountDownLatch accepted = new CountDownLatch(1);
        final Connex.Server server = Connex.server(protocol(), ephemeral(), MAX_FRAME_LENGTH,
                (phase, connection) -> {
                    final Acceptor listener = new Acceptor(connection);
                    acceptor.set(listener);
                    accepted.countDown();
                    return listener;
                });
        final AtomicReference<Initiator> initiator = new AtomicReference<>();
        final Connection client = Connex.client(protocol(), server.localAddress(), MAX_FRAME_LENGTH,
                (phase, connection) -> {
                    final Initiator listener = new Initiator(connection, burst);
                    initiator.set(listener);
                    return listener;
                });
        return new Pair(server, client, initiator.get(), acceptor, accepted);
    }

    private static @NotNull InetSocketAddress ephemeral() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    }

    private static @NotNull ListenerFactory acceptor() {
        return (phase, connection) -> new Acceptor(connection);
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declareInitialPhase(LOGIN)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, HELLO_CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, GREETING_ID,
                        Greeting.class, GreetingListener.class, GREETING_CODEC)
                .build();
    }

    private record Pair(Connex.Server server,
                        Connection client,
                        Initiator initiator,
                        AtomicReference<Acceptor> acceptor,
                        CountDownLatch accepted) {

        private List<String> serverHeard(final int count) throws InterruptedException {
            assertThat(this.accepted.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the server has to have accepted the connection before its listener can be read")
                    .isTrue();
            return this.acceptor.get().awaitAtLeast(count);
        }

        private void close() {
            this.client.close();
            this.server.close();
        }
    }

    interface HelloListener extends PacketListener {

        void onHello(Hello packet);
    }

    interface GreetingListener extends PacketListener {

        void onGreeting(Greeting packet);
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

    record Greeting(String name) implements Packet<GreetingListener> {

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

    private static final class Acceptor implements HelloListener, GreetingListener {

        private final Connection connection;

        private final LinkedBlockingQueue<String> heard = new LinkedBlockingQueue<>();

        private Acceptor(final @NotNull Connection connection) {
            this.connection = connection;
        }

        private List<String> awaitAtLeast(final int count) throws InterruptedException {
            final List<String> collected = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                final String next = this.heard.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                if (next == null) {
                    break;
                }
                collected.add(next);
            }
            return collected;
        }

        @Override
        public void onHello(final Hello packet) {
            this.heard.add(packet.name());
            if (TRIGGER.equals(packet.name())) {
                this.connection.send(new Greeting(packet.name()));
            }
        }

        @Override
        public void onGreeting(final Greeting packet) {
            // The acceptor never reads one; it is the initiator that is greeted.
        }
    }

    private static final class Initiator implements HelloListener, GreetingListener {

        private final Connection connection;

        private final LinkedBlockingQueue<String> heard = new LinkedBlockingQueue<>();

        private final CountDownLatch greeted = new CountDownLatch(1);

        private final CountDownLatch outsideSendsReturned = new CountDownLatch(1);

        private final int burst;

        private Initiator(final @NotNull Connection connection, final int burst) {
            this.connection = connection;
            this.burst = burst;
        }

        private List<String> awaitAtLeast(final int count) throws InterruptedException {
            final List<String> collected = new ArrayList<>();
            for (int index = 0; index < count; index++) {
                final String next = this.heard.poll(WAIT_SECONDS, TimeUnit.SECONDS);
                if (next == null) {
                    break;
                }
                collected.add(next);
            }
            return collected;
        }

        private boolean awaitGreeting() throws InterruptedException {
            return this.greeted.await(WAIT_SECONDS, TimeUnit.SECONDS);
        }

        @Override
        public void onHello(final Hello packet) {
            // The initiator never reads one; it is the acceptor that is told hello.
        }

        @Override
        public void onGreeting(final Greeting packet) {
            this.heard.add(packet.name());
            // Released before the burst rather than after it, so that a test thread waiting here is
            // released while this listener still holds the event loop, and the burst waits until
            // that thread's sends have returned.
            this.greeted.countDown();
            if (this.burst > 0) {
                try {
                    assertThat(this.outsideSendsReturned.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            for (int index = 0; index < this.burst; index++) {
                this.connection.send(new Hello("inside-" + index));
            }
        }
    }
}
