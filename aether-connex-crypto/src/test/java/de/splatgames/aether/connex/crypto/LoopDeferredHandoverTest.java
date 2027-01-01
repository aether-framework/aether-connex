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
import io.netty.channel.AdaptiveRecvByteBufAllocator;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;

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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A late handover to TLS deferred through {@code channel.eventLoop().execute(...)} by a listener that
 * runs on the event loop, over real loopback sockets, on either end of the connection.
 *
 * <p>Netty reads a socket again in the same pass of its read loop when a read filled the buffer it
 * was given, and runs queued tasks only after that pass. The peer here ends the switch packet exactly
 * at the end of the first read Netty makes on a fresh connection and sends one more packet behind it,
 * so without a pause the second read would frame that packet in the clear phase before the deferred
 * handover runs.
 */
class LoopDeferredHandoverTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final String CERTIFIED_HOST = "correct.example";

    private static final int PORT = 25565;

    private static final int WAIT_SECONDS = 30;

    private static final int LONGEST_NAME = 64;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    private EventLoopGroup loops;

    private final List<String> plaintextSide = new CopyOnWriteArrayList<>();

    private final List<String> protectedSide = new CopyOnWriteArrayList<>();

    private final CompletableFuture<Channel> connexEnd = new CompletableFuture<>();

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
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @RepeatedTest(10)
    void anAcceptorReadsNothingAfterTheSwitchPacketInTheClearPhase() throws Exception {
        final Channel peer = connect(CryptoHandover.Role.ACCEPTOR);
        peer.writeAndFlush(switchEndingTheFirstReadThenOneMore()).sync();

        final Channel connex = this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(connex.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the packet behind the switch packet reaches the TLS handler the handover "
                        + "installed, which refuses it as not a TLS record")
                .isTrue();
        assertThat(this.plaintextSide)
                .as("the packets ahead of the switch packet are ordinary plaintext, the one behind it "
                        + "is never handled in the clear phase")
                .isNotEmpty()
                .doesNotContain("behind");
        assertThat(this.protectedSide).isEmpty();
        peer.close().sync();
    }

    @RepeatedTest(10)
    void anInitiatorReadsNothingAfterTheSwitchPacketInTheClearPhase() throws Exception {
        final Channel peer = connect(CryptoHandover.Role.INITIATOR);
        peer.writeAndFlush(switchEndingTheFirstReadThenOneMore()).sync();
        // The initiator writes its ClientHello once it has handed over; the peer answers it.
        final SslHandler answering = peerTls(peer, CryptoHandover.Role.ACCEPTOR);
        peer.eventLoop().submit(() -> peer.pipeline().addFirst(answering)).sync();

        final Channel connex = this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(connex.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the packet behind the switch packet reaches the TLS handler, which refuses it")
                .isTrue();
        assertThat(this.plaintextSide).isNotEmpty().doesNotContain("behind");
        assertThat(this.protectedSide).isEmpty();
        peer.close().sync();
    }

    @RepeatedTest(10)
    void anAcceptorWhosePeerSendsOnlyTheSwitchPacketCompletesTheHandshake() throws Exception {
        final Channel peer = connect(CryptoHandover.Role.ACCEPTOR);
        peer.writeAndFlush(Unpooled.wrappedBuffer(framed("switch"))).sync();
        final Channel connex = this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (connex.eventLoop().submit(() -> connex.pipeline().get(SslHandler.class) == null).get()) {
            assertThat(System.nanoTime()).as("the connection hands over").isLessThan(deadline);
            Thread.sleep(1);
        }
        final SslHandler tls = peerTls(peer, CryptoHandover.Role.INITIATOR);
        peer.eventLoop().submit(() -> peer.pipeline().addFirst(tls)).sync();

        assertThat(tls.handshakeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(tls.handshakeFuture().isSuccess()).isTrue();
        peer.writeAndFlush(Unpooled.wrappedBuffer(framed("over-tls"))).sync();
        final long arrival = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (this.protectedSide.isEmpty()) {
            assertThat(System.nanoTime()).isLessThan(arrival);
            Thread.sleep(1);
        }
        assertThat(this.protectedSide).containsExactly("over-tls");
        assertThat(this.plaintextSide).isEmpty();
        peer.close().sync();
    }

    // Padding packets, then the switch packet ending at the last byte of Netty's first read, then one
    // packet more, written at once.
    private static ByteBuf switchEndingTheFirstReadThenOneMore() {
        final byte[] theSwitch = framed("switch");
        final ByteBuf write = Unpooled.buffer();
        int padding = AdaptiveRecvByteBufAllocator.DEFAULT_INITIAL - theSwitch.length;
        while (padding > 0) {
            // A frame of a name of n characters is three bytes longer than the name, for n below 128.
            final byte[] pad = framed("p".repeat(Math.min(LONGEST_NAME, padding - 3)));
            write.writeBytes(pad);
            padding -= pad.length;
        }
        assertThat(padding).isZero();
        return write.writeBytes(theSwitch).writeBytes(framed("behind"));
    }

    private Channel connect(final CryptoHandover.@NotNull Role connexRole) throws Exception {
        final PacketDirection inbound = connexRole == CryptoHandover.Role.ACCEPTOR
                ? PacketDirection.TO_ACCEPTOR : PacketDirection.TO_INITIATOR;
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(inbound), inbound, MAX_FRAME_LENGTH);
        final ChannelHandler installing = new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(final SocketChannel channel) {
                connex.install(channel, (phase, connection) -> LOGIN.equals(phase)
                        ? new Switcher(channel, connection, connexRole)
                        : (HelloListener) packet -> LoopDeferredHandoverTest.this.protectedSide.add(packet.name()));
                LoopDeferredHandoverTest.this.connexEnd.complete(channel);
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
            // Installed once connected: a connection is installed on a channel that has a peer. The peer
            // writes nothing before the test tells it to.
            connected.eventLoop().submit(() -> connected.pipeline().addLast(installing)).sync();
        }
        this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
        return connexRole == CryptoHandover.Role.ACCEPTOR ? connected : rawEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    // The listener of the clear phase, on the event loop: "switch" defers the handover to a task on
    // the loop; everything else is recorded as plaintext.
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
                LoopDeferredHandoverTest.this.plaintextSide.add(packet.name());
                return;
            }
            this.channel.eventLoop().execute(() -> {
                CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY,
                        stageFor(this.role), this.role);
                this.connection.enterPhase(PLAY);
            });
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

    private static SslHandler peerTls(final @NotNull Channel peer, final CryptoHandover.@NotNull Role role) {
        final TlsCryptoStage tls = role == CryptoHandover.Role.ACCEPTOR
                ? acceptorTls : TlsCryptoStage.forInitiator(trustManager);
        return (SslHandler) tls.handoverAt(new CryptoHandover(null, PLAY,
                role == CryptoHandover.Role.ACCEPTOR ? peer.remoteAddress() : peer(), role));
    }

    private static CryptoStage stageFor(final CryptoHandover.@NotNull Role role) {
        final TlsCryptoStage tls = role == CryptoHandover.Role.ACCEPTOR
                ? acceptorTls : TlsCryptoStage.forInitiator(trustManager);
        return handover -> PLAY.equals(handover.entering())
                ? tls.handoverAt(new CryptoHandover(null, handover.entering(),
                        role == CryptoHandover.Role.ACCEPTOR ? handover.remoteAddress() : peer(), role))
                : null;
    }

    private static Protocol protocol(final @NotNull PacketDirection inbound) {
        return new PacketRegistry()
                .declarePhase(LOGIN)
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
