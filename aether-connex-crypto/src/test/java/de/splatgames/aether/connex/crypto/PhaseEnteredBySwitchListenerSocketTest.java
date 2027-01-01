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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import java.net.InetSocketAddress;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A listener of the switch packet that moves the connection into the plaintext phase with the declared
 * transition into the encrypted phase and queues the handover to TLS in the same call, over real
 * loopback sockets.
 *
 * <p>The switch packet arrives in a phase that holds nothing back: {@code hello} leads only into
 * {@code login}, and {@code login} is the phase that leads into the encrypted {@code play}. Whether
 * the frames behind the switch packet are held back is decided by the phase the listener left the
 * connection in, so a packet the peer wrote behind the switch packet never reaches a listener,
 * whether it came in the same read or in the next read of the same pass of Netty's read loop. A peer
 * that waits after the switch packet completes the handshake.
 *
 * @author Erik Pförtner
 * @since 0.1.3
 */
class PhaseEnteredBySwitchListenerSocketTest {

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

    @BeforeEach
    void startTheLoops() {
        this.loops = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopTheLoops() throws Exception {
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Where the packet behind the switch packet arrives.
     */
    enum Read {
        // One read carries the switch packet and the packet behind it.
        THE_SAME_READ,
        // The read buffer ends with the switch packet, so the packet behind it comes with the next
        // read of the same pass of Netty's read loop, before any queued task runs.
        THE_NEXT_READ
    }

    static Stream<Arguments> cases() {
        return Stream.of(DispatchMode.values())
                .flatMap(mode -> Stream.of(Read.values()).map(read -> Arguments.of(mode, read)));
    }

    @ParameterizedTest(name = "login {0}, the packet behind in {1}")
    @MethodSource("cases")
    void aPacketBehindTheSwitchPacketNeverReachesAListener(final @NotNull DispatchMode loginMode,
                                                           final @NotNull Read read) throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(loginMode), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final List<Ends> all = new ArrayList<>();
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, read);
                all.add(ends);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed("switch"), framed("behind"))).sync();

                    ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS);
                    assertThat(ends.clear())
                            .as("delivered in the clear by the time the queued handover ran")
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

    @ParameterizedTest(name = "login {0}")
    @EnumSource(DispatchMode.class)
    void aPeerThatWaitsAfterTheSwitchPacketCompletesTheHandshake(final @NotNull DispatchMode loginMode)
            throws Exception {
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(loginMode), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, Read.THE_SAME_READ);
                try {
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
                    assertThat(ends.clear()).as("delivered in the clear").isEmpty();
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
                        @NotNull CompletableFuture<String> firstEncrypted) {

        void close() throws Exception {
            this.peer.close().sync();
            this.acceptor.close().sync();
            this.listening.close().sync();
        }
    }

    private @NotNull Ends connect(final @NotNull ConnexChannel connex, final @NotNull Read read)
            throws Exception {
        final List<String> clear = new CopyOnWriteArrayList<>();
        final List<String> encrypted = new CopyOnWriteArrayList<>();
        final CompletableFuture<Boolean> handoverRan = new CompletableFuture<>();
        final CompletableFuture<String> firstEncrypted = new CompletableFuture<>();
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final ServerBootstrap acceptor = new ServerBootstrap().group(this.loops)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final SocketChannel channel) {
                        connex.install(channel, (phase, connection) -> {
                            if (HELLO.equals(phase)) {
                                return new EnteringAndQueuing(channel, connection, clear, handoverRan);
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
        final Channel listening = acceptor.bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
        final Channel peer = new Bootstrap().group(this.loops).channel(NioSocketChannel.class)
                .handler(new Closing()).connect(listening.localAddress()).sync().channel();
        return new Ends(listening, peer, acceptorEnd.get(WAIT_SECONDS, TimeUnit.SECONDS), clear,
                encrypted, handoverRan, firstEncrypted);
    }

    // The listener of hello: "switch" enters login, the phase that leads into the encrypted one, and
    // queues the handover on the event loop before it returns.
    private static final class EnteringAndQueuing implements HelloListener {

        private final Channel channel;

        private final Connection connection;

        private final List<String> clear;

        private final CompletableFuture<Boolean> handoverRan;

        EnteringAndQueuing(final @NotNull Channel channel, final @NotNull Connection connection,
                           final @NotNull List<String> clear,
                           final @NotNull CompletableFuture<Boolean> handoverRan) {
            this.channel = channel;
            this.connection = connection;
            this.clear = clear;
            this.handoverRan = handoverRan;
        }

        @Override
        public void onHello(final Hello packet) {
            if (!"switch".equals(packet.name())) {
                this.clear.add("hello:" + packet.name());
                return;
            }
            this.connection.enterPhase(LOGIN);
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
                .declarePhase(HELLO)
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
