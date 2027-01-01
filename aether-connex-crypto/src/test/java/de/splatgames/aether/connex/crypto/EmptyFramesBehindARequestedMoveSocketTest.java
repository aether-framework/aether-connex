package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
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
import io.netty.channel.epoll.Epoll;
import io.netty.channel.epoll.EpollIoHandler;
import io.netty.channel.epoll.EpollServerSocketChannel;
import io.netty.channel.epoll.EpollSocketChannel;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalChannel;
import io.netty.channel.local.LocalIoHandler;
import io.netty.channel.local.LocalServerChannel;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.channel.uring.IoUring;
import io.netty.channel.uring.IoUringIoHandler;
import io.netty.channel.uring.IoUringServerSocketChannel;
import io.netty.channel.uring.IoUringSocketChannel;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Empty frames held back behind a move another thread asked for count against the offload queue
 * limit like any other frame.
 *
 * <p>HELLO is a phase on the event loop with a small offload queue limit; LOGIN is a plaintext phase
 * with a declared transition into the encrypted PLAY. The listener of the packet named "start" has
 * another thread ask for LOGIN with {@code requestPhase} and waits until that call has returned. The
 * move is then queued on the event loop behind the read under way, and every frame that read still
 * carries is held back without reading being paused. The peer follows "start" with many empty frames,
 * and the first handler of the acceptor passes everything on as one read, so that all of them reach
 * the dispatcher before the move can run, whatever the transport cut the bytes into.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class EmptyFramesBehindARequestedMoveSocketTest {

    private static final PhaseId HELLO = PhaseId.of("hello");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int ID = 0x00;

    private static final int QUEUE_LIMIT = 64;

    // Far more empty frames than the limit has bytes, so that each one has to be counted.
    private static final int EMPTY_FRAMES = 16 * QUEUE_LIMIT;

    private static final int WAIT = 30;

    private static final AtomicInteger LOCAL_ADDRESSES = new AtomicInteger();

    private EventLoopGroup loops;

    enum Transport {
        NIO,
        /** On Linux, where it must be available; skipped elsewhere. */
        EPOLL,
        /** Where the kernel offers io_uring; skipped where it does not. */
        IO_URING,
        LOCAL
    }

    @AfterEach
    void stop() throws Exception {
        if (this.loops != null) {
            this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT, TimeUnit.SECONDS);
        }
    }

    @ParameterizedTest
    @EnumSource(Transport.class)
    void emptyFramesHeldBehindARequestedMoveAreRefusedPastTheLimit(final @NotNull Transport transport)
            throws Exception {
        if (transport == Transport.EPOLL) {
            Assumptions.assumeTrue(System.getProperty("os.name", "").startsWith("Linux"),
                    "epoll exists only on Linux");
            Epoll.ensureAvailability();
        }
        if (transport == Transport.IO_URING) {
            Assumptions.assumeTrue(IoUring.isAvailable(), () -> "io_uring is not available here: "
                    + IoUring.unavailabilityCause());
        }
        this.loops = new MultiThreadIoEventLoopGroup(2,
                transport == Transport.NIO ? NioIoHandler.newFactory()
                        : transport == Transport.EPOLL ? EpollIoHandler.newFactory()
                        : transport == Transport.IO_URING ? IoUringIoHandler.newFactory()
                        : LocalIoHandler.newFactory());
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, 1024);
        final byte[] start = framed("start");
        final ByteBuf sent = Unpooled.buffer(start.length + EMPTY_FRAMES);
        sent.writeBytes(start);
        // A length prefix of zero, and nothing behind it: an empty frame.
        sent.writeZero(EMPTY_FRAMES);
        final List<String> delivered = new CopyOnWriteArrayList<>();
        final CompletableFuture<Throwable> failure = new CompletableFuture<>();
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final boolean sockets = transport != Transport.LOCAL;
        final SocketAddress address = sockets ? new InetSocketAddress("127.0.0.1", 0)
                : new LocalAddress("empty-frames-" + LOCAL_ADDRESSES.incrementAndGet());
        final Channel listening = new ServerBootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollServerSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringServerSocketChannel.class
                        : sockets ? NioServerSocketChannel.class : LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(final Channel channel) {
                        connex.install(channel, (phase, connection) -> {
                            if (!HELLO.equals(phase)) {
                                return (HelloListener) packet -> delivered.add(phase.name() + ":" + packet.name());
                            }
                            return (HelloListener) packet -> {
                                delivered.add("hello:" + packet.name());
                                if (!"start".equals(packet.name())) {
                                    return;
                                }
                                try {
                                    CompletableFuture.runAsync(() -> connection.requestPhase(LOGIN))
                                            .get(WAIT, TimeUnit.SECONDS);
                                } catch (final Exception e) {
                                    throw new IllegalStateException("The move into login failed.", e);
                                }
                            };
                        });
                        channel.pipeline().addFirst(new OneRead(sent.readableBytes()));
                        channel.pipeline().addLast(new Closing(failure));
                        acceptorEnd.complete(channel);
                    }
                }).bind(address).sync().channel();
        final Channel peer = new Bootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringSocketChannel.class
                        : sockets ? NioSocketChannel.class : LocalChannel.class)
                .handler(new Closing(new CompletableFuture<>())).connect(listening.localAddress()).sync().channel();
        try {
            final Channel acceptor = acceptorEnd.get(WAIT, TimeUnit.SECONDS);
            peer.writeAndFlush(sent).sync();

            final Throwable reported = failure.get(WAIT, TimeUnit.SECONDS);
            assertThat(reported).as("the refusal of the acceptor").isInstanceOf(ProtocolViolationException.class);
            assertThat(((ProtocolViolationException) reported).code())
                    .as("refused for holding too much, not later for an empty packet: %s", reported.getMessage())
                    .isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG);
            assertThat(acceptor.closeFuture().await(WAIT, TimeUnit.SECONDS)).as("the acceptor closed").isTrue();
            assertThat(delivered).as("only the packet that asked for the move").containsExactly("hello:start");
        } finally {
            peer.close().sync();
            listening.close().sync();
        }
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(HELLO, PhaseAttributes.defaults().withOffloadQueueLimit(QUEUE_LIMIT))
                .declarePhase(LOGIN, PhaseAttributes.defaults())
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(HELLO)
                .declareTransition(HELLO, LOGIN)
                .declareTransition(LOGIN, PLAY)
                .register(HELLO, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    /**
     * The first handler of the acceptor: collects what arrives until it has the given number of bytes
     * and passes them on as one read, so that no transport decides where the frames are cut.
     */
    private static final class OneRead extends ChannelInboundHandlerAdapter {

        private final int total;

        private ByteBuf collected;

        private OneRead(final int total) {
            this.total = total;
        }

        @Override
        public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object message) {
            final ByteBuf bytes = (ByteBuf) message;
            if (this.collected == null) {
                this.collected = ctx.alloc().buffer(this.total);
            }
            try {
                this.collected.writeBytes(bytes);
            } finally {
                bytes.release();
            }
            if (this.collected.readableBytes() >= this.total) {
                final ByteBuf all = this.collected;
                this.collected = Unpooled.EMPTY_BUFFER;
                ctx.fireChannelRead(all);
            }
        }

        @Override
        public void handlerRemoved(final @NotNull ChannelHandlerContext ctx) {
            if (this.collected != null) {
                this.collected.release();
            }
        }
    }

    /** Releases what reaches the end of a pipeline, and records and closes on a failure. */
    private static final class Closing extends ChannelInboundHandlerAdapter {

        private final CompletableFuture<Throwable> failure;

        Closing(final @NotNull CompletableFuture<Throwable> failure) {
            this.failure = failure;
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            this.failure.complete(cause);
            ctx.close();
        }
    }

    private static byte @NotNull [] framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        final ByteBuf frame = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(body).writeVarInt(ID);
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
