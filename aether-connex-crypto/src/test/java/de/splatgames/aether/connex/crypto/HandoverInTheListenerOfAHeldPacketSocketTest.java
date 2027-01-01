package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.Hello;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloCodec;
import de.splatgames.aether.connex.crypto.CoalescedClientHelloTest.HelloListener;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.InetSocketAddress;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A handover to TLS made in the listener of the switch packet, as documented, when that packet was
 * held back because the listener of a packet ahead of it in the same read queued a task or another
 * thread used the event loop meanwhile - over real loopback sockets, on the acceptor.
 *
 * <p>The listener of a held packet runs from a task, after the read. A peer that sent a packet and
 * the switch packet at once and then waited is accepted all the same: packets ahead of the switch
 * packet are ordinary. Everything the peer sent behind the switch packet is still refused, and
 * nothing of it reaches a listener: whole packets are still held back and refuse the connection with
 * {@code AC3006}, and bytes that form no packet go to the TLS handler, which refuses them. A handover
 * the listener of a held packet queues, instead of making it, refuses packets bundled ahead of the
 * switch packet as before.
 *
 * @author Erik Pförtner
 * @since 0.1.3
 */
class HandoverInTheListenerOfAHeldPacketSocketTest {

    private static final PhaseId HELLO = PhaseId.of("hello");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int WAIT_SECONDS = 30;

    private static final int TRIALS = 20;

    // The outcome with another thread on the event loop depends on when its tasks arrive.
    private static final int TRIALS_UNDER_LOAD = 60;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    private EventLoopGroup acceptorLoop;

    private EventLoopGroup peerLoop;

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor("correct.example");
        final KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("peer", certificate.cert());
        final TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        trustManager = (X509ExtendedTrustManager) factory.getTrustManagers()[0];
        acceptorTls = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());
    }

    @BeforeEach
    void startTheLoops() {
        // One loop for the acceptor, so that the other thread of the tests under load uses the loop
        // of the connection for certain.
        this.acceptorLoop = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        this.peerLoop = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopTheLoops() throws Exception {
        this.acceptorLoop.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
        this.peerLoop.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aPacketAheadWhoseListenerQueuedATaskDoesNotRefuseAPeerThatWaited() throws Exception {
        for (int trial = 0; trial < TRIALS; trial++) {
            try (Ends ends = connect(LOGIN, Ahead.QUEUES_A_TASK, Switch.IN_THE_LISTENER)) {
                ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("first"), framed("switch"))).sync();

                completesTheHandshake(ends);
                assertThat(ends.clear()).as("delivered in the clear").containsExactly("login:first");
            }
        }
    }

    @Test
    void anotherThreadUsingTheEventLoopDoesNotRefuseAPeerThatWaited() throws Exception {
        for (int trial = 0; trial < TRIALS_UNDER_LOAD; trial++) {
            try (Ends ends = connect(LOGIN, Ahead.QUEUES_NOTHING, Switch.IN_THE_LISTENER);
                 Load load = Load.on(ends.acceptor().eventLoop())) {
                ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("first"), framed("switch"))).sync();

                completesTheHandshake(ends);
                assertThat(ends.clear()).as("delivered in the clear").containsExactly("login:first");
            }
        }
    }

    @Test
    void aPacketAheadThatEnteredThePhaseOfTheSwitchPacketDoesNotRefuseAPeerThatWaited() throws Exception {
        for (int trial = 0; trial < TRIALS; trial++) {
            try (Ends ends = connect(HELLO, Ahead.QUEUES_NOTHING, Switch.IN_THE_LISTENER)) {
                ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("enter"), framed("switch"))).sync();

                completesTheHandshake(ends);
                assertThat(ends.clear()).as("delivered in the clear").containsExactly("hello:enter");
            }
        }
    }

    @Test
    void aPacketBehindTheSwitchPacketIsRefusedUndelivered() throws Exception {
        for (int trial = 0; trial < TRIALS; trial++) {
            try (Ends ends = connect(LOGIN, Ahead.QUEUES_A_TASK, Switch.IN_THE_LISTENER)) {
                ends.peer().writeAndFlush(Unpooled.wrappedBuffer(
                        framed("first"), framed("switch"), framed("behind"))).sync();

                assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the handover went ahead").isFalse();
                endsWithNothingBehindTheSwitchPacketDelivered(ends);
                assertThat(ends.failures().awaitOne(message -> message.startsWith(
                        "AC3006 The peer sent 1 further packet(s) after the packet this connection's "
                                + "encryption handover was bound to, before the channel was taken over.")))
                        .as("the refusal was reported to the pipeline, which heard: %s", ends.failures().all())
                        .isTrue();
            }
        }
    }

    @Test
    void aPacketBehindTheSwitchPacketIsRefusedUndeliveredUnderLoad() throws Exception {
        for (int trial = 0; trial < TRIALS_UNDER_LOAD; trial++) {
            try (Ends ends = connect(LOGIN, Ahead.QUEUES_NOTHING, Switch.IN_THE_LISTENER);
                 Load load = Load.on(ends.acceptor().eventLoop())) {
                ends.peer().writeAndFlush(Unpooled.wrappedBuffer(
                        framed("first"), framed("switch"), framed("behind"))).sync();

                // Held back, the packet behind refuses the handover; not held back, it is still
                // waiting in the frame decoder and the TLS handler refuses it. Either way it ends.
                endsWithNothingBehindTheSwitchPacketDelivered(ends);
            }
        }
    }

    @Test
    void bytesBehindTheSwitchPacketThatFormNoPacketGoToTheTlsHandler() throws Exception {
        for (int trial = 0; trial < TRIALS; trial++) {
            try (Ends ends = connect(LOGIN, Ahead.QUEUES_A_TASK, Switch.IN_THE_LISTENER)) {
                ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("first"), framed("switch"),
                        new byte[] {0x08, 0x00, 0x06, 'b', 'e'})).sync();

                // The handover goes ahead and hands the waiting bytes to the TLS handler it installed.
                endsWithNothingBehindTheSwitchPacketDelivered(ends);
                // The TLS handler closes the channel before its failure is reported, so wait for it.
                assertThat(ends.failures().awaitOne(
                        message -> message.contains("not an SSL/TLS record: 0800066265")))
                        .as("the TLS handler's refusal was reported to the pipeline, which heard: %s",
                                ends.failures().all())
                        .isTrue();
            }
        }
    }

    @Test
    void aHandoverQueuedByTheListenerOfAHeldPacketStillRefusesPacketsBundledAhead() throws Exception {
        for (int trial = 0; trial < TRIALS; trial++) {
            try (Ends ends = connect(LOGIN, Ahead.QUEUES_A_TASK, Switch.QUEUED)) {
                ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("first"), framed("switch"))).sync();

                assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the handover went ahead").isFalse();
                endsWithNothingBehindTheSwitchPacketDelivered(ends);
                assertThat(ends.failures().awaitOne(message -> message.startsWith(
                        "AC3006 The peer sent 1 further packet(s) in the same read as the packet this "
                                + "connection's encryption handover was bound to, and this handover was made "
                                + "after that read had been delivered")))
                        .as("the refusal was reported to the pipeline, which heard: %s", ends.failures().all())
                        .isTrue();
            }
        }
    }

    private static void completesTheHandshake(final @NotNull Ends ends) throws Exception {
        assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the handover in the listener went ahead; reported to the pipeline: %s", ends.failures().all())
                .isTrue();
        final SslHandler tls = (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(new CryptoHandover(null, PLAY,
                        InetSocketAddress.createUnresolved("correct.example", 25565),
                        CryptoHandover.Role.INITIATOR));
        ends.peer().eventLoop().submit(() -> ends.peer().pipeline().addFirst(tls)).sync();
        assertThat(tls.handshakeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(tls.handshakeFuture().isSuccess()).as("the handshake succeeds").isTrue();
        ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("over-tls"))).sync();
        assertThat(ends.firstEncrypted().get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo("over-tls");
    }

    private static void endsWithNothingBehindTheSwitchPacketDelivered(final @NotNull Ends ends)
            throws Exception {
        assertThat(ends.acceptor().closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the connection ends").isTrue();
        assertThat(ends.clear()).as("delivered in the clear").containsExactly("login:first");
        assertThat(ends.encrypted()).as("delivered in the encrypted phase").isEmpty();
    }

    /**
     * What the listener of a packet ahead of the switch packet does.
     */
    enum Ahead {
        QUEUES_NOTHING,
        QUEUES_A_TASK
    }

    /**
     * How the listener of the switch packet hands over.
     */
    enum Switch {
        IN_THE_LISTENER,
        QUEUED
    }

    private record Ends(@NotNull Channel listening, @NotNull Channel peer, @NotNull Channel acceptor,
                        @NotNull List<String> clear, @NotNull List<String> encrypted,
                        @NotNull Reported failures, @NotNull CompletableFuture<Boolean> handoverRan,
                        @NotNull CompletableFuture<String> firstEncrypted) implements AutoCloseable {

        @Override
        public void close() throws Exception {
            this.peer.close().sync();
            this.acceptor.close().sync();
            this.listening.close().sync();
        }
    }

    // Another thread that queues tasks on an event loop for as long as it is open, as a thread of the
    // application does when it sends on a connection of that loop.
    private record Load(@NotNull AtomicBoolean running, @NotNull Thread thread) implements AutoCloseable {

        static @NotNull Load on(final @NotNull EventLoop loop) throws InterruptedException {
            final AtomicBoolean running = new AtomicBoolean(true);
            final CountDownLatch underWay = new CountDownLatch(1);
            final Thread thread = new Thread(() -> {
                while (running.get()) {
                    try {
                        loop.execute(underWay::countDown);
                    } catch (final RejectedExecutionException theLoopHasStopped) {
                        return;
                    }
                    Thread.onSpinWait();
                }
            }, "load-on-the-event-loop");
            thread.setDaemon(true);
            thread.start();
            assertThat(underWay.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("the load is under way").isTrue();
            return new Load(running, thread);
        }

        @Override
        public void close() throws InterruptedException {
            this.running.set(false);
            this.thread.join(TimeUnit.SECONDS.toMillis(WAIT_SECONDS));
        }
    }

    private @NotNull Ends connect(final @NotNull PhaseId initial, final @NotNull Ahead ahead,
                                  final @NotNull Switch way) throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(initial), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final List<String> clear = new CopyOnWriteArrayList<>();
        final List<String> encrypted = new CopyOnWriteArrayList<>();
        final Reported failures = new Reported();
        final CompletableFuture<Boolean> handoverRan = new CompletableFuture<>();
        final CompletableFuture<String> firstEncrypted = new CompletableFuture<>();
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final Channel listening = new ServerBootstrap().group(this.acceptorLoop)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final SocketChannel channel) {
                        connex.install(channel, (phase, connection) -> {
                            if (HELLO.equals(phase)) {
                                return new Clear(channel, connection, "hello:", ahead, way, clear, handoverRan);
                            }
                            if (LOGIN.equals(phase)) {
                                return new Clear(channel, connection, "login:", ahead, way, clear, handoverRan);
                            }
                            return (HelloListener) packet -> {
                                encrypted.add(packet.name());
                                firstEncrypted.complete(packet.name());
                            };
                        });
                        channel.pipeline().addLast(new Closing(failures));
                        acceptorEnd.complete(channel);
                    }
                }).bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
        final Channel peer = new Bootstrap().group(this.peerLoop).channel(NioSocketChannel.class)
                .handler(new Closing(null)).connect(listening.localAddress()).sync().channel();
        return new Ends(listening, peer, acceptorEnd.get(WAIT_SECONDS, TimeUnit.SECONDS), clear, encrypted,
                failures, handoverRan, firstEncrypted);
    }

    // The listener of both plaintext phases. "enter" moves the connection from hello into login, the
    // phase that leads into the encrypted one; "switch" hands over to TLS, in the listener or queued;
    // everything else is a packet of the clear phase.
    private static final class Clear implements HelloListener {

        private final Channel channel;

        private final Connection connection;

        private final String phase;

        private final Ahead ahead;

        private final Switch way;

        private final List<String> clear;

        private final CompletableFuture<Boolean> handoverRan;

        Clear(final @NotNull Channel channel, final @NotNull Connection connection, final @NotNull String phase,
              final @NotNull Ahead ahead, final @NotNull Switch way, final @NotNull List<String> clear,
              final @NotNull CompletableFuture<Boolean> handoverRan) {
            this.channel = channel;
            this.connection = connection;
            this.phase = phase;
            this.ahead = ahead;
            this.way = way;
            this.clear = clear;
            this.handoverRan = handoverRan;
        }

        @Override
        public void onHello(final Hello packet) {
            if ("switch".equals(packet.name())) {
                if (this.way == Switch.QUEUED) {
                    this.channel.eventLoop().execute(this::handOver);
                } else {
                    handOver();
                }
                return;
            }
            this.clear.add(this.phase + packet.name());
            if ("enter".equals(packet.name())) {
                this.connection.enterPhase(LOGIN);
            }
            if (this.ahead == Ahead.QUEUES_A_TASK) {
                this.channel.eventLoop().execute(() -> { });
            }
        }

        private void handOver() {
            try {
                CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY,
                        handover -> PLAY.equals(handover.entering())
                                ? acceptorTls.handoverAt(new CryptoHandover(null, PLAY,
                                        handover.remoteAddress(), CryptoHandover.Role.ACCEPTOR))
                                : null,
                        CryptoHandover.Role.ACCEPTOR);
                this.connection.enterPhase(PLAY);
                this.handoverRan.complete(true);
            } catch (final RuntimeException refused) {
                this.handoverRan.complete(false);
            }
        }
    }

    // What reached exceptionCaught on the acceptor's side. A channel can close before the failure
    // that closed it is reported, so a test waits for the report and does not read it at the close.
    private static final class Reported {

        private final List<String> messages = new ArrayList<>();

        synchronized void add(final @NotNull String message) {
            this.messages.add(message);
            notifyAll();
        }

        // Waits for a message that matches, and answers whether one came in time.
        synchronized boolean awaitOne(final @NotNull Predicate<String> matches) throws InterruptedException {
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (this.messages.stream().noneMatch(matches)) {
                final long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
                if (remaining <= 0) {
                    return false;
                }
                wait(remaining);
            }
            return true;
        }

        synchronized @NotNull List<String> all() {
            return List.copyOf(this.messages);
        }
    }

    private static final class Closing extends ChannelInboundHandlerAdapter {

        private final @Nullable Reported failures;

        Closing(final @Nullable Reported failures) {
            this.failures = failures;
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            if (this.failures != null) {
                this.failures.add(String.valueOf(cause.getMessage()));
            }
            ctx.close();
        }
    }

    // hello leads only into login, and login is the phase that leads into the encrypted play. A
    // connection that starts in login has no phase hello.
    private static @NotNull Protocol protocol(final @NotNull PhaseId initial) {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec());
        if (HELLO.equals(initial)) {
            registry.declarePhase(HELLO)
                    .declareTransition(HELLO, LOGIN)
                    .register(HELLO, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                            new HelloCodec());
        }
        return registry.declareInitialPhase(initial).build();
    }

    private static byte[] framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        final ByteBuf frame = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(body).writeVarInt(HELLO_ID);
            PacketBuffer.wrapping(body).writeString(name);
            PacketBuffer.wrapping(frame).writeVarInt(body.readableBytes());
            frame.writeBytes(body);
            final byte[] bytes = new byte[frame.readableBytes()];
            frame.readBytes(bytes);
            return bytes;
        } finally {
            body.release();
            frame.release();
        }
    }
}
