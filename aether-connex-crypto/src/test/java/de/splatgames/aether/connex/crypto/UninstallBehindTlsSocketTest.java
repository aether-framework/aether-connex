package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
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
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.handler.ssl.SniHandler;
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.util.DomainWildcardMappingBuilder;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Leaving the framework for TLS of the application's own: the listener of "switch" puts an
 * {@code SslHandler} or an {@code SniHandler} first, its own handler last and uninstalls, at once or
 * through {@code execute}, over real loopback sockets. The peer writes "switch", a packet and a line
 * of plaintext at once. Nothing that arrived in the clear reaches the handler behind the TLS handler:
 * the uninstall refuses the connection with {@code AC3006} instead of passing it on.
 */
class UninstallBehindTlsSocketTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int WAIT_SECONDS = 30;

    private static final int REPEATS = 10;

    private static SslContext serverTls;

    private EventLoopGroup loops;

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor("correct.example");
        serverTls = SslContextBuilder.forServer(certificate.key(), certificate.cert()).build();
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
     * The TLS handler the listener puts in front of the framing layer.
     */
    enum Tls {
        SSL_HANDLER,
        SNI_HANDLER;

        @NotNull ChannelHandler handlerFor(final @NotNull Channel channel) {
            return this == SSL_HANDLER
                    ? serverTls.newHandler(channel.alloc())
                    : new SniHandler(new DomainWildcardMappingBuilder<>(serverTls).build());
        }
    }

    static Stream<Arguments> ways() {
        return Stream.of(Tls.values()).flatMap(tls -> Stream.of(
                Arguments.of(tls, DispatchMode.EVENT_LOOP, false),
                Arguments.of(tls, DispatchMode.EVENT_LOOP, true),
                Arguments.of(tls, DispatchMode.ORDERED_OFFLOAD, true)));
    }

    @ParameterizedTest(name = "{0} {1} deferred={2}")
    @MethodSource("ways")
    void nothingThatArrivedInTheClearReachesTheHandlerBehindTls(final @NotNull Tls tls,
                                                                final @NotNull DispatchMode mode,
                                                                final boolean deferred) throws Exception {
        for (int repeat = 0; repeat < REPEATS; repeat++) {
            final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode), PacketDirection.TO_ACCEPTOR,
                    MAX_FRAME_LENGTH);
            final ByteArrayOutputStream app = new ByteArrayOutputStream();
            final CompletableFuture<Throwable> reported = new CompletableFuture<>();
            final CompletableFuture<Channel> end = new CompletableFuture<>();
            try {
                final Channel listening = new ServerBootstrap().group(this.loops)
                        .channel(NioServerSocketChannel.class)
                        .childHandler(new ChannelInitializer<SocketChannel>() {
                            @Override
                            protected void initChannel(final SocketChannel channel) {
                                connex.install(channel, (phase, connection) -> (HelloListener) packet -> {
                                    if (!"switch".equals(packet.name())) {
                                        return;
                                    }
                                    final Runnable leave = () -> {
                                        channel.pipeline().addFirst(tls.handlerFor(channel));
                                        channel.pipeline().addLast(new Recording(app, reported));
                                        connex.uninstall(channel);
                                    };
                                    if (deferred) {
                                        channel.eventLoop().execute(leave);
                                    } else {
                                        leave.run();
                                    }
                                });
                                end.complete(channel);
                            }
                        }).bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
                final Channel peer = new Bootstrap().group(this.loops).channel(NioSocketChannel.class)
                        .handler(new Discarding()).connect(listening.localAddress()).sync().channel();
                final Channel connexChannel = end.get(WAIT_SECONDS, TimeUnit.SECONDS);
                peer.writeAndFlush(Unpooled.wrappedBuffer(framed("switch"), framed("behind"),
                        "DELETE ALL\n".getBytes(StandardCharsets.US_ASCII))).sync();

                assertThat(connexChannel.closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the uninstall refuses the connection").isTrue();
                synchronized (app) {
                    assertThat(app.size()).as("bytes passed on behind the TLS handler").isZero();
                }
                assertThat(reported.get(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the refusal reported to the pipeline")
                        .isInstanceOfSatisfying(ProtocolViolationException.class, refusal ->
                                assertThat(refusal.code()).isEqualTo(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER));
                peer.close().sync();
                listening.close().sync();
            } finally {
                connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
            }
        }
    }

    private static final class Recording extends ChannelInboundHandlerAdapter {

        private final ByteArrayOutputStream app;

        private final CompletableFuture<Throwable> reported;

        Recording(final @NotNull ByteArrayOutputStream app, final @NotNull CompletableFuture<Throwable> reported) {
            this.app = app;
            this.reported = reported;
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            try {
                final ByteBuf buffer = (ByteBuf) message;
                final byte[] bytes = new byte[buffer.readableBytes()];
                buffer.getBytes(buffer.readerIndex(), bytes);
                synchronized (this.app) {
                    this.app.writeBytes(bytes);
                }
            } finally {
                ReferenceCountUtil.release(message);
            }
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            this.reported.complete(cause);
            ctx.close();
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

    private static Protocol protocol(final @NotNull DispatchMode mode) {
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
}
