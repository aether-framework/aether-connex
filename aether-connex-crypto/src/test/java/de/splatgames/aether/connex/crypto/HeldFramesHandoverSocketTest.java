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
 * A late handover to TLS queued by the listener of the switch packet before it returns, over real
 * loopback sockets, on both ends and in both dispatch modes, with the peer's packets written at once.
 *
 * <p>A packet written behind the switch packet is held back until the handover has run, which then
 * refuses it with {@code AC3006}: it never reaches a listener. Packets written ahead of the switch
 * packet in the same write are delivered as plaintext; a queued handover then refuses the connection
 * for them, as in 0.1.1, and only a handover made in the listener itself completes the handshake.
 */
class HeldFramesHandoverSocketTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final String CERTIFIED_HOST = "correct.example";

    private static final int PORT = 25565;

    private static final int WAIT_SECONDS = 30;

    private static final int REPEATS = 10;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    private EventLoopGroup loops;

    private ConnexChannel connex;

    private final List<String> plaintextSide = new CopyOnWriteArrayList<>();

    private final List<String> protectedSide = new CopyOnWriteArrayList<>();

    private final CompletableFuture<Channel> connexEnd = new CompletableFuture<>();

    // Whether the listener of the switch packet makes the handover at once rather than queuing it.
    private boolean inline;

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

    @RepeatedTest(REPEATS)
    void offloadedAcceptorNeverHandsOnAPacketBehindTheSwitchPacket() throws Exception {
        aPacketBehindTheSwitchPacketIsRefusedUndelivered(CryptoHandover.Role.ACCEPTOR, DispatchMode.ORDERED_OFFLOAD);
    }

    @RepeatedTest(REPEATS)
    void offloadedInitiatorNeverHandsOnAPacketBehindTheSwitchPacket() throws Exception {
        aPacketBehindTheSwitchPacketIsRefusedUndelivered(CryptoHandover.Role.INITIATOR, DispatchMode.ORDERED_OFFLOAD);
    }

    @RepeatedTest(REPEATS)
    void eventLoopAcceptorNeverHandsOnAPacketBehindTheSwitchPacket() throws Exception {
        aPacketBehindTheSwitchPacketIsRefusedUndelivered(CryptoHandover.Role.ACCEPTOR, DispatchMode.EVENT_LOOP);
    }

    @RepeatedTest(REPEATS)
    void eventLoopInitiatorNeverHandsOnAPacketBehindTheSwitchPacket() throws Exception {
        aPacketBehindTheSwitchPacketIsRefusedUndelivered(CryptoHandover.Role.INITIATOR, DispatchMode.EVENT_LOOP);
    }

    @RepeatedTest(REPEATS)
    void offloadedAcceptorRefusesPacketsBundledAheadOfAQueuedSwitch() throws Exception {
        packetsAheadOfAQueuedSwitchAreRefusedAfterTheFact(CryptoHandover.Role.ACCEPTOR, DispatchMode.ORDERED_OFFLOAD);
    }

    @RepeatedTest(REPEATS)
    void offloadedInitiatorRefusesPacketsBundledAheadOfAQueuedSwitch() throws Exception {
        packetsAheadOfAQueuedSwitchAreRefusedAfterTheFact(CryptoHandover.Role.INITIATOR, DispatchMode.ORDERED_OFFLOAD);
    }

    @RepeatedTest(REPEATS)
    void eventLoopAcceptorRefusesPacketsBundledAheadOfAQueuedSwitch() throws Exception {
        packetsAheadOfAQueuedSwitchAreRefusedAfterTheFact(CryptoHandover.Role.ACCEPTOR, DispatchMode.EVENT_LOOP);
    }

    @RepeatedTest(REPEATS)
    void eventLoopInitiatorRefusesPacketsBundledAheadOfAQueuedSwitch() throws Exception {
        packetsAheadOfAQueuedSwitchAreRefusedAfterTheFact(CryptoHandover.Role.INITIATOR, DispatchMode.EVENT_LOOP);
    }

    @RepeatedTest(REPEATS)
    void eventLoopAcceptorAcceptsPacketsBundledAheadOfASwitchInTheListener() throws Exception {
        this.inline = true;
        packetsAheadOfTheSwitchPacketAreOrdinary(CryptoHandover.Role.ACCEPTOR, DispatchMode.EVENT_LOOP);
    }

    @RepeatedTest(REPEATS)
    void eventLoopInitiatorAcceptsPacketsBundledAheadOfASwitchInTheListener() throws Exception {
        this.inline = true;
        packetsAheadOfTheSwitchPacketAreOrdinary(CryptoHandover.Role.INITIATOR, DispatchMode.EVENT_LOOP);
    }

    private void packetsAheadOfAQueuedSwitchAreRefusedAfterTheFact(final CryptoHandover.@NotNull Role role,
                                                                   final @NotNull DispatchMode mode)
            throws Exception {
        final Channel peer = connect(role, mode);
        peer.writeAndFlush(Unpooled.wrappedBuffer(framed("first"), framed("second"), framed("switch"))).sync();
        final Channel connexChannel = this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);

        assertThat(connexChannel.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("a handover queued after the read refuses packets bundled ahead of the switch packet, "
                        + "as in 0.1.1").isTrue();
        this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(this.plaintextSide).containsExactly("first", "second");
        assertThat(this.protectedSide).isEmpty();
        peer.close().sync();
    }

    private void aPacketBehindTheSwitchPacketIsRefusedUndelivered(final CryptoHandover.@NotNull Role role,
                                                                  final @NotNull DispatchMode mode) throws Exception {
        final Channel peer = connect(role, mode);
        peer.writeAndFlush(Unpooled.wrappedBuffer(framed("switch"), framed("behind"))).sync();
        final Channel connexChannel = this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);

        assertThat(connexChannel.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("AC3006 ends the connection").isTrue();
        this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(this.plaintextSide)
                .as("the packet behind the switch packet was held back and discarded, never handed to "
                        + "the listener of the clear phase")
                .isEmpty();
        assertThat(this.protectedSide).isEmpty();
        peer.close().sync();
    }

    private void packetsAheadOfTheSwitchPacketAreOrdinary(final CryptoHandover.@NotNull Role role,
                                                          final @NotNull DispatchMode mode) throws Exception {
        final Channel peer = connect(role, mode);
        final ByteBuf bundle = Unpooled.wrappedBuffer(framed("first"), framed("second"), framed("switch"));
        final Channel connexChannel = this.connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
        final SslHandler tls;
        if (role == CryptoHandover.Role.INITIATOR) {
            // The peer answers the ClientHello the initiator writes once it has handed over, so its
            // own handler goes in right behind the write, in the same task, before that can arrive.
            tls = peerTls(peer, CryptoHandover.Role.ACCEPTOR);
            peer.eventLoop().submit(() -> {
                peer.writeAndFlush(bundle);
                peer.pipeline().addFirst(tls);
            }).sync();
        } else {
            peer.writeAndFlush(bundle).sync();
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (connexChannel.eventLoop().submit(() -> connexChannel.pipeline().get(SslHandler.class) == null)
                    .get()) {
                assertThat(connexChannel.isOpen()).as("the connection is not refused").isTrue();
                assertThat(System.nanoTime()).as("the connection hands over").isLessThan(deadline);
                Thread.sleep(1);
            }
            tls = peerTls(peer, CryptoHandover.Role.INITIATOR);
            peer.eventLoop().submit(() -> peer.pipeline().addFirst(tls)).sync();
        }

        assertThat(tls.handshakeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(tls.handshakeFuture().isSuccess())
                .as("a peer that bundles packets ahead of the switch packet is not refused")
                .isTrue();
        peer.writeAndFlush(Unpooled.wrappedBuffer(framed("over-tls"))).sync();
        final long arrival = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (this.protectedSide.isEmpty()) {
            assertThat(System.nanoTime()).isLessThan(arrival);
            Thread.sleep(1);
        }
        assertThat(this.protectedSide).containsExactly("over-tls");
        assertThat(this.plaintextSide).containsExactly("first", "second");
        peer.close().sync();
    }

    private Channel connect(final CryptoHandover.@NotNull Role connexRole, final @NotNull DispatchMode mode)
            throws Exception {
        final PacketDirection inbound = connexRole == CryptoHandover.Role.ACCEPTOR
                ? PacketDirection.TO_ACCEPTOR : PacketDirection.TO_INITIATOR;
        this.connex = ConnexChannel.forProtocol(protocol(inbound, mode), inbound, MAX_FRAME_LENGTH);
        final ChannelHandler installing = new ChannelInitializer<SocketChannel>() {
            @Override
            protected void initChannel(final SocketChannel channel) {
                HeldFramesHandoverSocketTest.this.connex.install(channel, (phase, connection) -> LOGIN.equals(phase)
                        ? new Switcher(channel, connection, connexRole)
                        : (HelloListener) packet -> HeldFramesHandoverSocketTest.this.protectedSide.add(packet.name()));
                HeldFramesHandoverSocketTest.this.connexEnd.complete(channel);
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

    // The listener of the clear phase: "switch" queues the handover on the event loop before it
    // returns, as the documented route says for either dispatch mode, or makes it at once where the
    // test asks for that; everything else is plaintext.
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
                HeldFramesHandoverSocketTest.this.plaintextSide.add(packet.name());
                return;
            }
            final Runnable handover = () -> {
                CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY,
                        stageFor(this.role), this.role);
                this.connection.enterPhase(PLAY);
            };
            if (HeldFramesHandoverSocketTest.this.inline && this.channel.eventLoop().inEventLoop()) {
                handover.run();
            } else {
                this.channel.eventLoop().execute(handover);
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
