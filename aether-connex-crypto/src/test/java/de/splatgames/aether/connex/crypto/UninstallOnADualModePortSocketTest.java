package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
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
import io.netty.handler.ssl.OptionalSslHandler;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.handler.ssl.SslHandler;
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
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Leaving the framework with {@code uninstall} on a port that takes TLS and plaintext peers alike,
 * with Netty's {@code OptionalSslHandler} in the pipeline when the protocol is installed, over real
 * loopback sockets.
 *
 * <p>For a peer that starts no TLS the {@code OptionalSslHandler} leaves the pipeline, and the
 * connection reads in the clear. A listener that then puts an {@code SslHandler} first and uninstalls
 * is refused with {@code AC3006}: what the peer wrote behind the switch packet arrived in the clear and
 * does not reach the handler behind the TLS handler. For a peer that started TLS the
 * {@code OptionalSslHandler} replaced itself by an {@code SslHandler}; everything the connection holds
 * came through it, and an uninstall passes it on to the next handler as it does on any connection.
 *
 * @author Erik Pförtner
 * @since 0.1.3
 */
class UninstallOnADualModePortSocketTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int WAIT_SECONDS = 30;

    private static final int REPEATS = 10;

    private static SslContext serverTls;

    private static X509ExtendedTrustManager trustManager;

    private EventLoopGroup loops;

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor("correct.example");
        serverTls = SslContextBuilder.forServer(certificate.key(), certificate.cert()).build();
        final KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        store.setCertificateEntry("peer", certificate.cert());
        final TrustManagerFactory factory =
                TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(store);
        trustManager = (X509ExtendedTrustManager) factory.getTrustManagers()[0];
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
     * When the {@code OptionalSslHandler} is put in front of the framing layer.
     */
    enum Placed {
        BEFORE_THE_INSTALL,
        AFTER_THE_INSTALL
    }

    static Stream<Arguments> ways() {
        return Stream.of(Placed.values()).flatMap(placed -> Stream.of(
                Arguments.of(placed, DispatchMode.EVENT_LOOP, false),
                Arguments.of(placed, DispatchMode.EVENT_LOOP, true),
                Arguments.of(placed, DispatchMode.ORDERED_OFFLOAD, true)));
    }

    @ParameterizedTest(name = "OptionalSslHandler {0}, {1} deferred={2}")
    @MethodSource("ways")
    void whatAPeerWithoutTlsSentInTheClearDoesNotReachTheHandlerBehindALaterTlsHandler(
            final @NotNull Placed placed, final @NotNull DispatchMode mode, final boolean deferred)
            throws Exception {
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode), PacketDirection.TO_ACCEPTOR,
                MAX_FRAME_LENGTH);
        try {
            for (int repeat = 0; repeat < REPEATS; repeat++) {
                final Recording app = new Recording(0);
                final Reported failures = new Reported();
                final CompletableFuture<Channel> end = new CompletableFuture<>();
                final Channel listening = listen(connex, placed, end, failures, channel -> {
                    channel.pipeline().addFirst(serverTls.newHandler(channel.alloc()));
                    channel.pipeline().addLast(app);
                    connex.uninstall(channel);
                }, deferred);
                final Channel peer = new Bootstrap().group(this.loops).channel(NioSocketChannel.class)
                        .handler(new Discarding()).connect(listening.localAddress()).sync().channel();
                final Channel acceptor = end.get(WAIT_SECONDS, TimeUnit.SECONDS);
                peer.writeAndFlush(Unpooled.wrappedBuffer(framed("switch"), framed("behind"),
                        "DELETE ALL\n".getBytes(StandardCharsets.US_ASCII))).sync();

                assertThat(acceptor.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the uninstall refuses the connection").isTrue();
                assertThat(app.received()).as("bytes passed on behind the TLS handler").isEmpty();
                assertThat(failures.awaitOne(message -> message.startsWith(
                        "AC3006 The connection was uninstalled behind a TLS handler added in front "
                                + "of the framing layer")))
                        .as("the refusal was reported to the pipeline, which heard: %s", failures.all())
                        .isTrue();
                peer.close().sync();
                listening.close().sync();
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    static Stream<Arguments> modes() {
        return Stream.of(
                Arguments.of(DispatchMode.EVENT_LOOP, false),
                Arguments.of(DispatchMode.EVENT_LOOP, true),
                Arguments.of(DispatchMode.ORDERED_OFFLOAD, true));
    }

    @ParameterizedTest(name = "{0} deferred={1}")
    @MethodSource("modes")
    void whatAPeerWithTlsSentIsPassedOnToTheNextHandler(final @NotNull DispatchMode mode, final boolean deferred)
            throws Exception {
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode), PacketDirection.TO_ACCEPTOR,
                MAX_FRAME_LENGTH);
        try {
            for (int repeat = 0; repeat < REPEATS; repeat++) {
                // The frame of "behind" with its length prefix, nine bytes, and the fourteen of the line.
                final Recording app = new Recording(23);
                final Reported failures = new Reported();
                final CompletableFuture<Channel> end = new CompletableFuture<>();
                final Channel listening = listen(connex, Placed.BEFORE_THE_INSTALL, end, failures, channel -> {
                    channel.pipeline().addLast(app);
                    connex.uninstall(channel);
                }, deferred);
                final SslHandler tls = (SslHandler) TlsCryptoStage.forInitiator(trustManager)
                        .handoverAt(new CryptoHandover(null, PLAY,
                                InetSocketAddress.createUnresolved("correct.example", 25565),
                                CryptoHandover.Role.INITIATOR));
                final Channel peer = new Bootstrap().group(this.loops).channel(NioSocketChannel.class)
                        .handler(new ChannelInitializer<SocketChannel>() {
                            @Override
                            protected void initChannel(final SocketChannel channel) {
                                channel.pipeline().addLast(tls, new Discarding());
                            }
                        }).connect(listening.localAddress()).sync().channel();
                final Channel acceptor = end.get(WAIT_SECONDS, TimeUnit.SECONDS);
                assertThat(tls.handshakeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
                assertThat(tls.handshakeFuture().isSuccess()).as("the handshake succeeds").isTrue();
                peer.writeAndFlush(Unpooled.wrappedBuffer(framed("switch"), framed("behind"),
                        "NEXT PROTOCOL\n".getBytes(StandardCharsets.US_ASCII))).sync();

                assertThat(app.complete().get(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("bytes passed on to the handler behind the framework, reported to the pipeline: %s",
                                failures.all())
                        .isEqualTo(new byte[] {0x08, 0x00, 0x06, 'b', 'e', 'h', 'i', 'n', 'd',
                            'N', 'E', 'X', 'T', ' ', 'P', 'R', 'O', 'T', 'O', 'C', 'O', 'L', '\n'});
                assertThat(acceptor.isOpen()).as("the connection is not refused").isTrue();
                assertThat(failures.all()).as("reported to the pipeline").isEmpty();
                peer.close().sync();
                acceptor.close().sync();
                listening.close().sync();
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    /**
     * What the listener of the switch packet does with the channel, on the event loop.
     */
    private interface Leaving {

        void leave(@NotNull Channel channel);
    }

    private @NotNull Channel listen(final @NotNull ConnexChannel connex, final @NotNull Placed placed,
                                    final @NotNull CompletableFuture<Channel> end,
                                    final @NotNull Reported failures, final @NotNull Leaving leaving,
                                    final boolean deferred) throws Exception {
        return new ServerBootstrap().group(this.loops)
                .channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final SocketChannel channel) {
                        if (placed == Placed.BEFORE_THE_INSTALL) {
                            channel.pipeline().addLast(new OptionalSslHandler(serverTls));
                        }
                        connex.install(channel, (phase, connection) -> (HelloListener) packet -> {
                            if (!"switch".equals(packet.name())) {
                                return;
                            }
                            if (deferred) {
                                channel.eventLoop().execute(() -> leaving.leave(channel));
                            } else {
                                leaving.leave(channel);
                            }
                        });
                        if (placed == Placed.AFTER_THE_INSTALL) {
                            channel.pipeline().addFirst(new OptionalSslHandler(serverTls));
                        }
                        channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
                            @Override
                            public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
                                failures.add(String.valueOf(cause.getMessage()));
                                ctx.fireExceptionCaught(cause);
                            }
                        });
                        end.complete(channel);
                    }
                }).bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
    }

    // The handler the listener puts behind the framework before it uninstalls: it keeps what is
    // passed on to it, and says when as many bytes as the test expects have arrived.
    private static final class Recording extends ChannelInboundHandlerAdapter {

        private final ByteArrayOutputStream received = new ByteArrayOutputStream();

        private final CompletableFuture<byte[]> complete = new CompletableFuture<>();

        private final int expected;

        Recording(final int expected) {
            this.expected = expected;
        }

        @NotNull CompletableFuture<byte[]> complete() {
            return this.complete;
        }

        byte[] received() {
            synchronized (this.received) {
                return this.received.toByteArray();
            }
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            try {
                final ByteBuf buffer = (ByteBuf) message;
                final byte[] bytes = new byte[buffer.readableBytes()];
                buffer.getBytes(buffer.readerIndex(), bytes);
                synchronized (this.received) {
                    this.received.writeBytes(bytes);
                    if (this.received.size() >= this.expected) {
                        this.complete.complete(this.received.toByteArray());
                    }
                }
            } finally {
                ReferenceCountUtil.release(message);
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

    private static @NotNull Protocol protocol(final @NotNull DispatchMode mode) {
        return new PacketRegistry()
                .declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(mode))
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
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
