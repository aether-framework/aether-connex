package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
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
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SingleThreadEventLoop;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A late handover to TLS queued in ways holding frames back may not cover - from a callback after
 * the listener returned, with {@code schedule}, as a tail task of the event loop, or from another
 * thread well after the packet behind the switch packet was read - over real loopback sockets, on
 * both ends and in both dispatch modes, with the peer's packets written at once.
 *
 * <p>Whichever way it is queued, the connection ends with {@code AC3006} and never goes on into TLS
 * with a packet behind the switch packet handled in the clear. A tail task is covered: the packet
 * behind the switch packet reaches no listener. The others are refused as in 0.1.1, after the
 * packet was delivered.
 */
class UncoveredHandoverSocketTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final String CERTIFIED_HOST = "correct.example";

    private static final int PORT = 25565;

    private static final int WAIT_SECONDS = 30;

    private static final int REPEATS = 5;

    private static final int CALLBACK_DELAY_MILLIS = 20;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    private EventLoopGroup loops;

    private ConnexChannel connex;

    private final List<String> plaintextSide = new CopyOnWriteArrayList<>();

    private final List<String> protectedSide = new CopyOnWriteArrayList<>();

    private CompletableFuture<Channel> connexEnd = new CompletableFuture<>();

    private CompletableFuture<Throwable> thrown = new CompletableFuture<>();

    private CompletableFuture<Runnable> later = new CompletableFuture<>();

    private Deferral way = Deferral.LATER_CALLBACK;

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor(CERTIFIED_HOST);
        trustManager = trustManagerAccepting(certificate.cert());
        acceptorTls = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());
    }

    @BeforeEach
    void startTheLoops() {
        this.loops = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopTheLoops() throws Exception {
        if (this.connex != null) {
            this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    static Stream<Arguments> uncoveredWays() {
        return Stream.of(CryptoHandover.Role.values()).flatMap(role -> Stream.of(DispatchMode.values())
                .flatMap(mode -> Stream.of(Deferral.values()).map(way -> Arguments.of(role, mode, way))));
    }

    @ParameterizedTest(name = "{0} {1} {2}")
    @MethodSource("uncoveredWays")
    void aHandoverOutsideTheCoveredWindowEndsInARefusalNeverInTls(final CryptoHandover.@NotNull Role role,
                                                                   final @NotNull DispatchMode mode,
                                                                   final @NotNull Deferral way) throws Exception {
        for (int repeat = 0; repeat < REPEATS; repeat++) {
            this.connexEnd = new CompletableFuture<>();
            this.thrown = new CompletableFuture<>();
            this.later = new CompletableFuture<>();
            this.plaintextSide.clear();
            this.protectedSide.clear();
            this.way = way;
            final Channel peer = connect(role, mode);
            peer.writeAndFlush(Unpooled.wrappedBuffer(framed("switch"), framed("behind"))).sync();
            final Channel connexChannel = this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
            if (way == Deferral.FROM_ANOTHER_THREAD) {
                // The listener has long returned and the packet behind it has been read when the
                // handover is queued: an asynchronous check whose answer arrives later.
                final Runnable handover = this.later.get(WAIT_SECONDS, TimeUnit.SECONDS);
                Thread.sleep(CALLBACK_DELAY_MILLIS);
                connexChannel.eventLoop().execute(handover);
            }

            assertThat(connexChannel.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the connection is refused rather than handed over").isTrue();
            assertThat(this.thrown.get(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the handover itself refuses it")
                    .isInstanceOf(ProtocolViolationException.class)
                    .extracting(failure -> ((ProtocolViolationException) failure).code())
                    .isEqualTo(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER);
            this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
            if (way == Deferral.AFTER_ITERATION) {
                assertThat(this.plaintextSide)
                        .as("a tail task queued before the listener returned is covered")
                        .isEmpty();
            }
            assertThat(this.protectedSide).isEmpty();
            peer.close().sync();
        }
    }

    enum Deferral {
        LATER_CALLBACK,
        SCHEDULE_ZERO,
        AFTER_ITERATION,
        FROM_ANOTHER_THREAD
    }

    private Channel connect(final CryptoHandover.@NotNull Role connexRole, final @NotNull DispatchMode mode)
            throws Exception {
        final PacketDirection inbound = connexRole == CryptoHandover.Role.ACCEPTOR
                ? PacketDirection.TO_ACCEPTOR : PacketDirection.TO_INITIATOR;
        this.connex = ConnexChannel.forProtocol(protocol(inbound, mode), inbound, MAX_FRAME_LENGTH);
        final ChannelHandler installing = new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(final SocketChannel channel) {
                UncoveredHandoverSocketTest.this.connex.install(channel, (phase, connection) -> LOGIN.equals(phase)
                        ? new Switcher(channel, connection, connexRole)
                        : (HelloListener) packet -> UncoveredHandoverSocketTest.this.protectedSide.add(packet.name()));
                UncoveredHandoverSocketTest.this.connexEnd.complete(channel);
            }
        };
        final CompletableFuture<Channel> rawEnd = new CompletableFuture<>();
        final ChannelHandler raw = new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(final SocketChannel channel) {
                channel.pipeline().addLast(new Discarding());
                rawEnd.complete(channel);
            }
        };
        final Channel listening = new ServerBootstrap()
                .group(this.loops)
                .channel(NioServerSocketChannel.class)
                .childHandler(connexRole == CryptoHandover.Role.ACCEPTOR ? installing : raw)
                .bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
        final Channel connected = new Bootstrap()
                .group(this.loops)
                .channel(NioSocketChannel.class)
                .handler(connexRole == CryptoHandover.Role.ACCEPTOR ? raw : new ChannelInboundHandlerAdapter())
                .connect(listening.localAddress()).sync().channel();
        if (connexRole == CryptoHandover.Role.INITIATOR) {
            connected.eventLoop().submit(() -> connected.pipeline().addLast(installing)).sync();
        }
        this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
        return connexRole == CryptoHandover.Role.ACCEPTOR ? connected : rawEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    // The listener of the clear phase: "switch" queues the handover in the way under test;
    // everything else is plaintext.
    private final class Switcher implements HelloListener {

        private final Channel channel;

        private final Connection connection;

        private final CryptoHandover.Role role;

        Switcher(final @NotNull Channel channel, final @NotNull Connection connection,
                 final CryptoHandover.@NotNull Role role) {
            this.channel = channel;
            this.connection = connection;
            this.role = role;
        }

        @Override
        public void onHello(final Hello packet) {
            if (!"switch".equals(packet.name())) {
                UncoveredHandoverSocketTest.this.plaintextSide.add(packet.name());
                return;
            }
            final Runnable handover = () -> {
                try {
                    CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY,
                            stageFor(this.role), this.role);
                    this.connection.enterPhase(PLAY);
                    UncoveredHandoverSocketTest.this.thrown.complete(null);
                } catch (final RuntimeException refused) {
                    UncoveredHandoverSocketTest.this.thrown.complete(refused);
                }
            };
            switch (UncoveredHandoverSocketTest.this.way) {
                case LATER_CALLBACK -> CompletableFuture.delayedExecutor(CALLBACK_DELAY_MILLIS, TimeUnit.MILLISECONDS)
                        .execute(() -> this.channel.eventLoop().execute(handover));
                case SCHEDULE_ZERO -> this.channel.eventLoop().schedule(handover, 0, TimeUnit.NANOSECONDS);
                case AFTER_ITERATION -> ((SingleThreadEventLoop) this.channel.eventLoop())
                        .executeAfterEventLoopIteration(handover);
                case FROM_ANOTHER_THREAD -> UncoveredHandoverSocketTest.this.later.complete(handover);
                default -> throw new IllegalStateException();
            }
        }
    }

    private static final class Discarding extends ChannelInboundHandlerAdapter {

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            ctx.close();
        }
    }

    private static CryptoStage stageFor(final CryptoHandover.@NotNull Role role) {
        final TlsCryptoStage tls = role == CryptoHandover.Role.ACCEPTOR
                ? acceptorTls : TlsCryptoStage.forInitiator(trustManager);
        return handover -> PLAY.equals(handover.entering())
                ? tls.handoverAt(new CryptoHandover(null, handover.entering(),
                        role == CryptoHandover.Role.ACCEPTOR ? handover.remoteAddress() : peer(), role))
                : null;
    }

    private static Protocol protocol(final @NotNull PacketDirection inbound, final @NotNull DispatchMode mode) {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(mode))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, inbound, HELLO_ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, inbound, HELLO_ID, Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static SocketAddress peer() {
        return InetSocketAddress.createUnresolved(CERTIFIED_HOST, PORT);
    }

    private static byte[] framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        PacketBuffer.wrapping(body).writeVarInt(HELLO_ID);
        PacketBuffer.wrapping(body).writeString(name);
        final ByteBuf frame = Unpooled.buffer();
        PacketBuffer.wrapping(frame).writeVarInt(body.readableBytes());
        frame.writeBytes(body);
        body.release();
        final byte[] bytes = new byte[frame.readableBytes()];
        frame.readBytes(bytes);
        frame.release();
        return bytes;
    }

    private static X509ExtendedTrustManager trustManagerAccepting(final @NotNull X509Certificate accepted)
            throws Exception {
        final KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("peer", accepted);
        final TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        return (X509ExtendedTrustManager) factory.getTrustManagers()[0];
    }
}
