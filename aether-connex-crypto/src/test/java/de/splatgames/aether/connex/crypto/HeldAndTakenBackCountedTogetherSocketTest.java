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
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Frames held back and packets taken back from the offload thread are counted together, in one sum,
 * against the offload queue limit.
 *
 * <p>HELLO is offloaded; LOGIN is a plaintext phase with a declared transition into the encrypted
 * PLAY. Both declare the same small limit, which "y" is counted against in LOGIN. The listener of
 * "switch" waits until packet "x" waits behind it, asks for LOGIN with {@code requestPhase} and
 * waits again. The move takes "x" back from the offload thread
 * and stops reading. The application then reads once more on its own, as a handler that calls
 * {@code read()} does, and that read carries "y", which is held back. Each of "x" and "y" is within
 * the limit, both together are not, so "y" is refused with {@code AC4013}.
 */
@Timeout(value = 120, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HeldAndTakenBackCountedTogetherSocketTest {

    private static final PhaseId HELLO = PhaseId.of("hello");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int ID = 0x00;

    private static final int QUEUE_LIMIT = 64;

    // A name that makes a frame of a little more than half the limit.
    private static final String HALF = "-".repeat(36);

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
    void aFrameHeldBehindPacketsTakenBackIsRefusedWhenBothTogetherPassTheLimit(final @NotNull Transport transport)
            throws Exception {
        run(transport, true);
    }

    /**
     * Once the packets taken back have been handed to the offload thread again they no longer count:
     * a frame of the same size held back later, in the phase the move led into, is held, not refused.
     */
    @ParameterizedTest
    @EnumSource(Transport.class)
    void packetsHandedBackNoLongerCountAgainstTheLimit(final @NotNull Transport transport) throws Exception {
        run(transport, false);
    }

    private void run(final @NotNull Transport transport, final boolean pastTheLimit) throws Exception {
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
        final byte[] x = framed("x" + HALF);
        final byte[] y = framed("y" + HALF);
        assertThat(x.length).as("one frame is within the limit").isLessThan(QUEUE_LIMIT);
        assertThat(x.length + y.length).as("both together are not").isGreaterThan(QUEUE_LIMIT);
        final Delivered delivered = new Delivered();
        final CompletableFuture<Throwable> failure = new CompletableFuture<>();
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final CountDownLatch inTheListener = new CountDownLatch(1);
        final CountDownLatch xWaits = new CountDownLatch(1);
        final CountDownLatch asked = new CountDownLatch(1);
        final CountDownLatch leave = new CountDownLatch(1);
        final Arrived arrived = new Arrived(framed("switch").length + x.length);
        final boolean sockets = transport != Transport.LOCAL;
        final SocketAddress address = sockets ? new InetSocketAddress("127.0.0.1", 0)
                : new LocalAddress("counted-together-" + LOCAL_ADDRESSES.incrementAndGet());
        final Channel listening = new ServerBootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollServerSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringServerSocketChannel.class
                        : sockets ? NioServerSocketChannel.class : LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(final Channel channel) {
                        connex.install(channel, (phase, connection) -> (HelloListener) packet -> {
                            delivered.add(phase.name() + ":" + packet.name());
                            if ("a".equals(packet.name())) {
                                // A task queued by the listener: the connection pauses behind "a" until
                                // it has run, and holds what follows in the same read.
                                channel.eventLoop().execute(() -> { });
                            }
                            if (!HELLO.equals(phase) || !"switch".equals(packet.name())) {
                                return;
                            }
                            inTheListener.countDown();
                            await(xWaits);
                            connection.requestPhase(LOGIN);
                            asked.countDown();
                            await(leave);
                        });
                        channel.pipeline().addFirst(arrived);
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
            peer.writeAndFlush(Unpooled.wrappedBuffer(framed("switch"))).sync();
            await(inTheListener);
            peer.writeAndFlush(Unpooled.wrappedBuffer(x)).sync();
            arrived.await();
            xWaits.countDown();
            await(asked);
            // Behind the move, which the call above queued on the event loop: "x" has been taken back
            // and reading has stopped.
            final boolean reading = acceptor.eventLoop().submit(() -> acceptor.config().isAutoRead())
                    .get(WAIT, TimeUnit.SECONDS);
            assertThat(reading).as("the move stopped reading").isFalse();
            if (!pastTheLimit) {
                leave.countDown();
                delivered.await("x" + HALF);
                // One write, so "b" is read with "a" and held while the connection pauses behind "a".
                final byte[] a = framed("a");
                final byte[] b = framed("b" + HALF);
                final byte[] both = new byte[a.length + b.length];
                System.arraycopy(a, 0, both, 0, a.length);
                System.arraycopy(b, 0, both, a.length, b.length);
                peer.writeAndFlush(Unpooled.wrappedBuffer(both)).sync();
                delivered.await("b" + HALF);
                assertThat(failure).as("no refusal").isNotDone();
                assertThat(acceptor.isOpen()).as("the acceptor is open").isTrue();
                assertThat(delivered.all()).as("delivered")
                        .containsExactly("hello:switch", "hello:x" + HALF, "login:a", "login:b" + HALF);
                return;
            }
            peer.writeAndFlush(Unpooled.wrappedBuffer(y)).sync();
            // One more read, asked for by the application while the connection is paused.
            acceptor.eventLoop().submit(acceptor::read).get(WAIT, TimeUnit.SECONDS);

            final Throwable reported = failure.completeOnTimeout(null, WAIT, TimeUnit.SECONDS).get();
            assertThat(reported).as("the refusal; delivered: %s", delivered)
                    .isInstanceOf(ProtocolViolationException.class);
            assertThat(((ProtocolViolationException) reported).code())
                    .as("refused for holding too much: %s", reported.getMessage())
                    .isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG);
            leave.countDown();
            assertThat(acceptor.closeFuture().await(WAIT, TimeUnit.SECONDS)).as("the acceptor closed").isTrue();
            assertThat(delivered.all()).as("delivered").containsExactly("hello:switch");
        } finally {
            leave.countDown();
            peer.close().sync();
            listening.close().sync();
            connex.shutdownOffloadedDelivery().await(WAIT, TimeUnit.SECONDS);
        }
    }

    private static void await(final @NotNull CountDownLatch latch) {
        try {
            assertThat(latch.await(WAIT, TimeUnit.SECONDS)).as("the latch opened").isTrue();
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(HELLO, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
                        .withOffloadQueueLimit(QUEUE_LIMIT))
                .declarePhase(LOGIN, PhaseAttributes.defaults().withOffloadQueueLimit(QUEUE_LIMIT))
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
     * The first handler of the acceptor: tells the test when the pipeline has been through a given
     * number of bytes.
     */
    private static final class Arrived extends ChannelInboundHandlerAdapter {

        private final int mark;

        private final CountDownLatch reached = new CountDownLatch(1);

        private int bytes;

        private Arrived(final int mark) {
            this.mark = mark;
        }

        @Override
        public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object message) {
            this.bytes += ((ByteBuf) message).readableBytes();
            ctx.fireChannelRead(message);
            if (this.bytes >= this.mark) {
                this.reached.countDown();
            }
        }

        private void await() throws InterruptedException {
            assertThat(this.reached.await(WAIT, TimeUnit.SECONDS)).as("the acceptor read the packets").isTrue();
        }
    }

    /**
     * What the listeners were handed, as "phase:name" in order, with a latch per name that opens when
     * a packet of that name has been handed over, so that a test waits for one without polling.
     */
    private static final class Delivered {

        private final List<String> entries = new CopyOnWriteArrayList<>();

        private final Map<String, CountDownLatch> arrivals = new ConcurrentHashMap<>();

        void add(final @NotNull String entry) {
            this.entries.add(entry);
            arrival(entry.substring(entry.indexOf(':') + 1)).countDown();
        }

        @NotNull List<String> all() {
            return List.copyOf(this.entries);
        }

        void await(final @NotNull String name) throws InterruptedException {
            assertThat(arrival(name).await(WAIT, TimeUnit.SECONDS))
                    .as("%s was delivered; delivered: %s", name, this.entries)
                    .isTrue();
        }

        private @NotNull CountDownLatch arrival(final @NotNull String name) {
            return this.arrivals.computeIfAbsent(name, key -> new CountDownLatch(1));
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
