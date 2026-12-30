package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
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
import io.netty.channel.ChannelOption;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A listener of an offloaded phase that leads nowhere encrypted moves the connection into the
 * plaintext phase with the declared transition into the encrypted one and queues the handover before
 * it returns: over real connections, nothing the peer sent behind the switch packet reaches a
 * listener.
 *
 * <p>The listener runs on the offload thread and cannot move the connection itself. It either asks
 * for the move with {@code requestPhase}, or has the event loop make it and waits. Either way the
 * event loop has gone on reading meanwhile, in the phase being left, which holds nothing back: what
 * the peer sent behind the switch packet is already waiting for the offload thread, or arrives while
 * the listener still runs. Each case is run several times, over NIO sockets and over the local
 * transport.
 */
class OffloadedPhaseEnteredBySwitchListenerSocketTest {

    private static final PhaseId HELLO = PhaseId.of("hello");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    // One length byte, one id byte, one string length byte and the six letters of "switch".
    private static final int SWITCH_FRAME_LENGTH = 9;

    private static final int READS_PER_PASS = 16;

    private static final int WAIT_SECONDS = 30;

    private static final int TRIALS = 10;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    private static final AtomicInteger LOCAL_ADDRESSES = new AtomicInteger();

    private EventLoopGroup loops;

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

    // Started by the test for the transport it runs on.
    private void startTheLoops(final @NotNull Transport transport) {
        this.loops = new MultiThreadIoEventLoopGroup(2,
                transport == Transport.NIO ? NioIoHandler.newFactory() : LocalIoHandler.newFactory());
    }

    @AfterEach
    void stopTheLoops() throws Exception {
        if (this.loops == null) {
            return;
        }
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * What carries the connection.
     */
    enum Transport {
        NIO,
        LOCAL
    }

    /**
     * How the listener on the offload thread gets the connection into the next phase.
     */
    enum Way {
        // connection.requestPhase, which the event loop carries out later; the listener goes on.
        REQUESTS_THE_MOVE,
        // A task on the event loop calls connection.enterPhase, and the listener waits for it.
        WAITS_FOR_THE_MOVE
    }

    /**
     * Where the packet behind the switch packet arrives.
     */
    enum Read {
        // One write carries the switch packet and the packet behind it.
        THE_SAME_WRITE,
        // The read buffer ends with the switch packet, so the packet behind it comes with the next
        // read of the same pass of Netty's read loop. Sockets only.
        THE_NEXT_READ,
        // Written while the listener of the switch packet is still running and has not yet asked for
        // the move, and read by the event loop before the listener goes on.
        A_LATER_WRITE
    }

    static Stream<Arguments> cases() {
        final List<Arguments> cases = new ArrayList<>();
        for (final Transport transport : Transport.values()) {
            for (final Way way : Way.values()) {
                for (final DispatchMode loginMode : DispatchMode.values()) {
                    for (final Read read : Read.values()) {
                        if (read != Read.THE_NEXT_READ || transport == Transport.NIO) {
                            cases.add(Arguments.of(transport, way, loginMode, read));
                        }
                    }
                }
            }
        }
        return cases.stream();
    }

    static Stream<Arguments> honestCases() {
        final List<Arguments> cases = new ArrayList<>();
        for (final Transport transport : Transport.values()) {
            for (final Way way : Way.values()) {
                for (final DispatchMode loginMode : DispatchMode.values()) {
                    cases.add(Arguments.of(transport, way, loginMode));
                }
            }
        }
        return cases.stream();
    }

    @ParameterizedTest(name = "{0}, the listener {1}, login {2}, the packet behind in {3}")
    @MethodSource("cases")
    void aPacketBehindTheSwitchPacketNeverReachesAListener(final @NotNull Transport transport,
                                                           final @NotNull Way way,
                                                           final @NotNull DispatchMode loginMode,
                                                           final @NotNull Read read) throws Exception {
        startTheLoops(transport);
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(loginMode), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final List<Ends> all = new ArrayList<>();
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, transport, way, read);
                all.add(ends);
                try {
                    if (read == Read.A_LATER_WRITE) {
                        ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("switch"))).sync();
                        ends.inTheListener().get(WAIT_SECONDS, TimeUnit.SECONDS);
                        ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("behind"))).sync();
                        // Twice through the acceptor's event loop: it has read what was written by
                        // the time the second task has run.
                        ends.acceptor().eventLoop().submit(() -> { }).sync();
                        ends.acceptor().eventLoop().submit(() -> { }).sync();
                        ends.listenerMayGoOn().countDown();
                    } else {
                        ends.peer().writeAndFlush(
                                Unpooled.wrappedBuffer(framed("switch"), framed("behind"))).sync();
                    }

                    final boolean wentAhead = ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS);
                    assertThat(ends.clear())
                            .as("delivered in the clear by the time the queued handover ran, which went "
                                    + "ahead: %s", wentAhead)
                            .isEmpty();
                    assertThat(ends.acceptor().closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the connection ends: the handover refuses what was held back, or the TLS "
                                    + "handler refuses the plaintext that was read after it")
                            .isTrue();
                } finally {
                    ends.close();
                }
            }
        } finally {
            // Waits for whatever was handed to the offload thread, so that nothing is delivered later.
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
        for (final Ends ends : all) {
            assertThat(ends.clear()).as("delivered in the clear").isEmpty();
            assertThat(ends.encrypted()).as("delivered in the encrypted phase").isEmpty();
        }
    }

    @ParameterizedTest(name = "{0}, the listener {1}, login {2}")
    @MethodSource("honestCases")
    void aPeerThatWaitsAfterTheSwitchPacketCompletesTheHandshake(final @NotNull Transport transport,
                                                                 final @NotNull Way way,
                                                                 final @NotNull DispatchMode loginMode)
            throws Exception {
        startTheLoops(transport);
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(loginMode), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, transport, way, Read.THE_SAME_WRITE);
                try {
                    // A packet ahead of the switch packet, in a read of its own, and handled before
                    // the switch packet is sent.
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("first"))).sync();
                    assertThat(ends.firstClear().get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo("hello:first");
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("switch"))).sync();

                    assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the queued handover went ahead").isTrue();
                    final SslHandler tls = (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                            .handoverAt(new CryptoHandover(null, PLAY,
                                    InetSocketAddress.createUnresolved("correct.example", 25565),
                                    CryptoHandover.Role.INITIATOR));
                    ends.peer().eventLoop().submit(() -> ends.peer().pipeline().addFirst(tls)).sync();
                    assertThat(tls.handshakeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
                    assertThat(tls.handshakeFuture().isSuccess()).as("the handshake succeeds").isTrue();
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("over-tls"))).sync();

                    assertThat(ends.firstEncrypted().get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo("over-tls");
                    assertThat(ends.clear()).as("delivered in the clear").containsExactly("hello:first");
                } finally {
                    ends.close();
                }
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private record Ends(@NotNull Channel listening, @NotNull Channel peer,
                        @NotNull Channel acceptor, @NotNull List<String> clear, @NotNull List<String> encrypted,
                        @NotNull CompletableFuture<Boolean> handoverRan,
                        @NotNull CompletableFuture<String> firstEncrypted,
                        @NotNull CompletableFuture<String> firstClear,
                        @NotNull CompletableFuture<Boolean> inTheListener,
                        @NotNull CountDownLatch listenerMayGoOn) {

        void close() throws Exception {
            this.listenerMayGoOn.countDown();
            this.peer.close().sync();
            this.acceptor.close().sync();
            this.listening.close().sync();
        }
    }

    private @NotNull Ends connect(final @NotNull ConnexChannel connex, final @NotNull Transport transport,
                                  final @NotNull Way way, final @NotNull Read read) throws Exception {
        final List<String> clear = new CopyOnWriteArrayList<>();
        final List<String> encrypted = new CopyOnWriteArrayList<>();
        final CompletableFuture<Boolean> handoverRan = new CompletableFuture<>();
        final CompletableFuture<String> firstEncrypted = new CompletableFuture<>();
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final CompletableFuture<String> firstClear = new CompletableFuture<>();
        final CompletableFuture<Boolean> inTheListener = new CompletableFuture<>();
        // Open from the start unless the test writes while the listener runs.
        final CountDownLatch listenerMayGoOn = new CountDownLatch(read == Read.A_LATER_WRITE ? 1 : 0);
        final boolean sockets = transport == Transport.NIO;
        final ServerBootstrap acceptor = new ServerBootstrap().group(this.loops)
                .channel(sockets ? NioServerSocketChannel.class : LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(final Channel channel) {
                        connex.install(channel, (phase, connection) -> {
                            if (HELLO.equals(phase)) {
                                return new EnteringAndQueuing(channel, connection, way, clear, handoverRan,
                                        firstClear, inTheListener, listenerMayGoOn);
                            }
                            if (LOGIN.equals(phase)) {
                                return (HelloListener) packet -> clear.add("login:" + packet.name());
                            }
                            return (HelloListener) packet -> {
                                encrypted.add(packet.name());
                                firstEncrypted.complete(packet.name());
                            };
                        });
                        channel.pipeline().addLast(new Closing());
                        acceptorEnd.complete(channel);
                    }
                });
        if (read == Read.THE_NEXT_READ) {
            // A read buffer of exactly the switch packet, and as many reads in one pass of the read
            // loop as the default allocator allows; an allocator set by hand allows one.
            acceptor.childOption(ChannelOption.RECVBUF_ALLOCATOR,
                    new FixedRecvByteBufAllocator(SWITCH_FRAME_LENGTH).maxMessagesPerRead(READS_PER_PASS));
        }
        final SocketAddress address = sockets ? new InetSocketAddress("127.0.0.1", 0)
                : new LocalAddress("offloaded-phase-entered-" + LOCAL_ADDRESSES.incrementAndGet());
        final Channel listening = acceptor.bind(address).sync().channel();
        final Channel peer = new Bootstrap().group(this.loops)
                .channel(sockets ? NioSocketChannel.class : LocalChannel.class)
                .handler(new Closing()).connect(listening.localAddress()).sync().channel();
        return new Ends(listening, peer, acceptorEnd.get(WAIT_SECONDS, TimeUnit.SECONDS), clear,
                encrypted, handoverRan, firstEncrypted, firstClear, inTheListener, listenerMayGoOn);
    }

    // The listener of hello, on the offload thread: "switch" gets the connection into login, the phase
    // that leads into the encrypted one, and queues the handover on the event loop before it returns.
    private static final class EnteringAndQueuing implements HelloListener {

        private final Channel channel;

        private final Connection connection;

        private final List<String> clear;

        private final CompletableFuture<Boolean> handoverRan;

        private final Way way;

        private final CompletableFuture<String> firstClear;

        private final CompletableFuture<Boolean> inTheListener;

        private final CountDownLatch mayGoOn;

        EnteringAndQueuing(final @NotNull Channel channel, final @NotNull Connection connection,
                           final @NotNull Way way, final @NotNull List<String> clear,
                           final @NotNull CompletableFuture<Boolean> handoverRan,
                           final @NotNull CompletableFuture<String> firstClear,
                           final @NotNull CompletableFuture<Boolean> inTheListener,
                           final @NotNull CountDownLatch mayGoOn) {
            this.channel = channel;
            this.connection = connection;
            this.way = way;
            this.clear = clear;
            this.handoverRan = handoverRan;
            this.firstClear = firstClear;
            this.inTheListener = inTheListener;
            this.mayGoOn = mayGoOn;
        }

        @Override
        public void onHello(final Hello packet) {
            if (!"switch".equals(packet.name())) {
                this.clear.add("hello:" + packet.name());
                this.firstClear.complete("hello:" + packet.name());
                return;
            }
            this.inTheListener.complete(true);
            try {
                if (!this.mayGoOn.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The listener was never allowed to go on.");
                }
                if (this.way == Way.REQUESTS_THE_MOVE) {
                    this.connection.requestPhase(LOGIN);
                } else {
                    this.channel.eventLoop().submit(() -> this.connection.enterPhase(LOGIN))
                            .get(WAIT_SECONDS, TimeUnit.SECONDS);
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("The listener was interrupted.", interrupted);
            } catch (final ExecutionException | TimeoutException failed) {
                throw new IllegalStateException("The move into login failed.", failed);
            }
            this.channel.eventLoop().execute(() -> {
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
            });
        }
    }

    private static final class Closing extends ChannelInboundHandlerAdapter {

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            ctx.close();
        }
    }

    private static @NotNull Protocol protocol(final @NotNull DispatchMode loginMode) {
        return new PacketRegistry()
                .declarePhase(HELLO, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(loginMode))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(HELLO)
                .declareTransition(HELLO, LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(HELLO, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .build();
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
