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
import org.junit.jupiter.api.Test;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A late handover to TLS made from the listener of an offloaded phase, over real loopback sockets.
 *
 * <p>The listener runs off the event loop and queues the handover through
 * {@code channel.eventLoop().execute(...)}. Until that task has run, the connection must not read
 * what the peer sent after the switch packet as packets of the plaintext phase.
 */
class OffloadedHandoverReadPauseTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId LOBBY = PhaseId.of("lobby");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final String CERTIFIED_HOST = "correct.example";

    private static final int PORT = 25565;

    private static final int WAIT_SECONDS = 60;

    private static X509ExtendedTrustManager trustManager;

    private static TlsCryptoStage acceptorTls;

    private EventLoopGroup loops;

    private ConnexChannel connex;

    private final CountDownLatch working = new CountDownLatch(1);

    private final CountDownLatch release = new CountDownLatch(1);

    private final List<String> plaintextSide = new CopyOnWriteArrayList<>();

    private final List<String> protectedSide = new CopyOnWriteArrayList<>();

    private final CompletableFuture<String> nextPlaintext = new CompletableFuture<>();

    private final CompletableFuture<String> nextProtected = new CompletableFuture<>();

    private final CompletableFuture<Channel> accepted = new CompletableFuture<>();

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
        this.release.countDown();
        if (this.connex != null) {
            this.connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @RepeatedTest(5)
    void aPacketSentWhileTheListenerOfTheSwitchPacketWorksNeverReachesThePlaintextPhase() throws Exception {
        final Channel client = connect(switchingProtocol());
        client.writeAndFlush(framed("switch")).sync();
        assertThat(this.working.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        final Channel server = this.accepted.get(WAIT_SECONDS, TimeUnit.SECONDS);

        assertThat(server.eventLoop().submit(() -> server.config().isAutoRead()).get(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the connection stops reading while the listener of a phase that leads into "
                        + "encryption works off the event loop")
                .isFalse();

        client.writeAndFlush(framed("extra")).sync();
        this.release.countDown();

        assertThat(server.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the bytes sent after the switch packet reach the TLS handler the handover "
                        + "installed, which refuses them as not a TLS record")
                .isTrue();
        assertThat(this.plaintextSide)
                .as("nothing sent after the switch packet is handled as a packet of the plaintext phase")
                .isEmpty();
        assertThat(this.protectedSide).isEmpty();
        client.close().sync();
    }

    @RepeatedTest(5)
    void aPeerThatSendsItsClientHelloWhileTheListenerWorksCompletesTheHandshake() throws Exception {
        final Channel client = connect(switchingProtocol());
        client.writeAndFlush(framed("switch")).sync();
        assertThat(this.working.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        final SslHandler tls = (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                .handoverAt(new CryptoHandover(null, LOGIN, peer(), CryptoHandover.Role.INITIATOR));
        client.eventLoop().submit(() -> client.pipeline().addFirst(tls)).sync();
        this.release.countDown();

        assertThat(tls.handshakeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(tls.handshakeFuture().isSuccess())
                .as("the ClientHello waited in the socket until the handover had run, and then went "
                        + "to the TLS handler")
                .isTrue();
        client.writeAndFlush(framed("over-tls")).sync();
        assertThat(this.nextProtected.get(WAIT_SECONDS, TimeUnit.SECONDS)).isEqualTo("over-tls");
        assertThat(this.plaintextSide).isEmpty();
        client.close().sync();
    }

    @Test
    void aListenerThatDoesNotSwitchLetsTheConnectionReadAgain() throws Exception {
        final Channel client = connect(switchingProtocol());
        client.writeAndFlush(framed("stay")).sync();
        assertThat(this.working.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        this.release.countDown();
        client.writeAndFlush(framed("next")).sync();

        assertThat(this.nextPlaintext.get(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("a packet that turned out not to be the switch packet does not leave the "
                        + "connection paused")
                .isEqualTo("next");
        final Channel server = this.accepted.get(WAIT_SECONDS, TimeUnit.SECONDS);
        assertThat(server.isOpen()).isTrue();
        client.close().sync();
    }

    @Test
    void aListenerThatThrowsEndsTheConnectionRatherThanLeavingItPaused() throws Exception {
        final Channel client = connect(switchingProtocol());
        client.writeAndFlush(framed("fail")).sync();
        assertThat(this.working.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        this.release.countDown();
        final Channel server = this.accepted.get(WAIT_SECONDS, TimeUnit.SECONDS);

        assertThat(server.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("a failed listener ends the connection through the usual failure path")
                .isTrue();
        client.close().sync();
    }

    @Test
    void anOffloadedPhaseThatLeadsIntoNoEncryptedPhaseReadsOnWhileItsListenerWorks() throws Exception {
        final Channel client = connect(plaintextOnlyProtocol());
        client.writeAndFlush(framed("stay")).sync();
        assertThat(this.working.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        final Channel server = this.accepted.get(WAIT_SECONDS, TimeUnit.SECONDS);

        assertThat(server.eventLoop().submit(() -> server.config().isAutoRead()).get(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("only phases that can lead into encryption pause; every other offloaded phase "
                        + "reads on as before")
                .isTrue();
        this.release.countDown();
        client.close().sync();
    }

    private Channel connect(final @NotNull Protocol protocol) throws Exception {
        this.connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final Channel listening = new ServerBootstrap()
                .group(this.loops)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final SocketChannel channel) {
                        OffloadedHandoverReadPauseTest.this.connex.install(channel, (phase, connection) ->
                                LOGIN.equals(phase) || LOBBY.equals(phase)
                                        ? new Switcher(channel, connection)
                                        : (HelloListener) packet -> {
                                            OffloadedHandoverReadPauseTest.this.protectedSide.add(packet.name());
                                            OffloadedHandoverReadPauseTest.this.nextProtected.complete(packet.name());
                                        });
                        OffloadedHandoverReadPauseTest.this.accepted.complete(channel);
                    }
                })
                .bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
        return new Bootstrap()
                .group(this.loops)
                .channel(NioSocketChannel.class)
                .handler(new Discarding())
                .connect(listening.localAddress()).sync().channel();
    }

    // The listener of the clear phase. "switch" hands over to TLS from a task on the event loop, as a
    // listener of an offloaded phase must; "stay" returns without switching; "fail" throws. Each of
    // the three holds the offload thread until the test lets it go.
    private final class Switcher implements HelloListener {

        private final Channel channel;

        private final Connection connection;

        Switcher(final @NotNull Channel channel, final @NotNull Connection connection) {
            this.channel = channel;
            this.connection = connection;
        }

        @Override
        public void onHello(final Hello packet) {
            switch (packet.name()) {
                case "switch" -> {
                    hold();
                    this.channel.eventLoop().execute(() -> {
                        CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY,
                                acceptorStage(), CryptoHandover.Role.ACCEPTOR);
                        this.connection.enterPhase(PLAY);
                    });
                }
                case "stay" -> hold();
                case "fail" -> {
                    hold();
                    throw new IllegalStateException("the listener failed on purpose");
                }
                default -> {
                    OffloadedHandoverReadPauseTest.this.plaintextSide.add(packet.name());
                    OffloadedHandoverReadPauseTest.this.nextPlaintext.complete(packet.name());
                }
            }
        }

        private void hold() {
            OffloadedHandoverReadPauseTest.this.working.countDown();
            try {
                if (!OffloadedHandoverReadPauseTest.this.release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("the test never let the listener go");
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(interrupted);
            }
        }
    }

    // The client's own inbound side: it reads nothing the test needs, and releases what arrives.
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

    private static CryptoStage acceptorStage() {
        return handover -> PLAY.equals(handover.entering())
                ? acceptorTls.handoverAt(new CryptoHandover(null, handover.entering(), handover.remoteAddress(),
                        handover.role()))
                : null;
    }

    private static Protocol switchingProtocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static Protocol plaintextOnlyProtocol() {
        return new PacketRegistry()
                .declarePhase(LOBBY, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(PLAY)
                .declareInitialPhase(LOBBY)
                .declareTransition(LOBBY, PLAY)
                .register(LOBBY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID,
                        Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static SocketAddress peer() {
        return InetSocketAddress.createUnresolved(CERTIFIED_HOST, PORT);
    }

    private static ByteBuf framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        final PacketBuffer payload = PacketBuffer.wrapping(body);
        payload.writeVarInt(HELLO_ID);
        payload.writeString(name);
        final ByteBuf frame = Unpooled.buffer();
        PacketBuffer.wrapping(frame).writeVarInt(body.readableBytes());
        frame.writeBytes(body);
        body.release();
        return frame;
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
