package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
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
import io.netty.handler.ssl.SslContext;
import io.netty.handler.ssl.SslContextBuilder;
import io.netty.util.ReferenceCountUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A move that no listener call asked for binds no handover to a packet.
 *
 * <p>The listener of the packet named "switch" queues nothing and returns. The peer then sends
 * "behind" in a write of its own, which is handled in the clear, and its listener returns too. Only
 * after that does the test thread make the move into LOGIN - with {@code requestPhase}, with
 * {@code sendAndRequestPhase}, or from a task on the event loop that enters LOGIN itself - and queue
 * the handover. Nothing held back what the peer sent behind the switch packet, so the handover is
 * refused with {@code AC3006}, through {@link CryptoInstaller} and through the seam an application
 * uses with its own {@code SslHandler} alike, in either dispatch mode of HELLO and on the NIO, epoll
 * and local transports. A move that is declined - into the phase the connection is already in -
 * binds nothing either.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HandoverAfterAnUnboundMoveSocketTest {

    private static final PhaseId HELLO = PhaseId.of("hello");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int ID = 0x00;

    private static final int WAIT = 30;

    private static final AtomicInteger LOCAL_ADDRESSES = new AtomicInteger();

    private static TlsCryptoStage acceptorStage;

    private static SslContext acceptorTls;

    private EventLoopGroup loops;

    enum Transport {
        NIO,
        /** On Linux, where it must be available; skipped elsewhere. */
        EPOLL,
        /** Where the kernel offers io_uring; skipped where it does not. */
        IO_URING,
        LOCAL
    }

    /** How the move into LOGIN comes about, after "behind" has been handled. */
    enum Move {
        /** Another thread calls {@code requestPhase(LOGIN)}; HELLO has no declared transition into PLAY. */
        REQUEST_PHASE,
        /** Another thread calls {@code sendAndRequestPhase(ack, LOGIN)}. */
        SEND_AND_REQUEST_PHASE,
        /** A task on the event loop enters LOGIN and hands over in the same run. */
        A_TASK_ENTERS_THE_PHASE,
        /** HELLO declares a transition into PLAY as well; another thread calls {@code requestPhase(LOGIN)}. */
        REQUEST_PHASE_OUT_OF_A_DECLARED_PHASE,
        /** HELLO declares a transition into PLAY; another thread asks for HELLO, which is declined. */
        A_DECLINED_REQUEST
    }

    /** Who makes the handover. */
    enum Handover {
        CRYPTO_INSTALLER,
        SEAM
    }

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor("correct.example");
        acceptorStage = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());
        acceptorTls = SslContextBuilder.forServer(certificate.key(), certificate.cert()).build();
    }

    @AfterEach
    void stopTheLoops() throws Exception {
        if (this.loops != null) {
            this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT, TimeUnit.SECONDS);
        }
    }

    static Stream<Arguments> cells() {
        final Stream.Builder<Arguments> cells = Stream.builder();
        for (final Transport transport : Transport.values()) {
            for (final DispatchMode mode : DispatchMode.values()) {
                for (final Move move : Move.values()) {
                    for (final Handover handover : Handover.values()) {
                        cells.add(Arguments.of(transport, mode, move, handover));
                    }
                }
            }
        }
        return cells.build();
    }

    @ParameterizedTest(name = "{0} {1} {2} {3}")
    @MethodSource("cells")
    void aHandoverBehindAMoveNoListenerCallAskedForIsRefused(final @NotNull Transport transport,
                                                             final @NotNull DispatchMode mode,
                                                             final @NotNull Move move,
                                                             final @NotNull Handover way) throws Exception {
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
        final boolean declared = move == Move.REQUEST_PHASE_OUT_OF_A_DECLARED_PHASE || move == Move.A_DECLINED_REQUEST;
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(mode, declared), PacketDirection.TO_ACCEPTOR, 1024);
        final List<String> clear = new CopyOnWriteArrayList<>();
        final List<String> failures = new CopyOnWriteArrayList<>();
        final CompletableFuture<Boolean> handoverRan = new CompletableFuture<>();
        final AtomicReference<RuntimeException> refusal = new AtomicReference<>();
        final AtomicReference<Connection> connection = new AtomicReference<>();
        final AtomicReference<Thread> listenerThread = new AtomicReference<>();
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final boolean sockets = transport != Transport.LOCAL;
        final SocketAddress address = sockets ? new InetSocketAddress("127.0.0.1", 0)
                : new LocalAddress("unbound-move-" + LOCAL_ADDRESSES.incrementAndGet());
        final Channel listening = new ServerBootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollServerSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringServerSocketChannel.class
                        : sockets ? NioServerSocketChannel.class : LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(final Channel channel) {
                        connection.set(connex.install(channel, (phase, c) -> (HelloListener) packet -> {
                            listenerThread.set(Thread.currentThread());
                            clear.add(phase.name() + ":" + packet.name());
                        }));
                        channel.pipeline().addLast(new Closing(failures));
                        acceptorEnd.complete(channel);
                    }
                }).bind(address).sync().channel();
        final Channel peer = new Bootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringSocketChannel.class
                        : sockets ? NioSocketChannel.class : LocalChannel.class)
                .handler(new Closing(new CopyOnWriteArrayList<>())).connect(listening.localAddress()).sync().channel();
        final Channel acceptor = acceptorEnd.get(WAIT, TimeUnit.SECONDS);
        try {
            peer.writeAndFlush(Unpooled.wrappedBuffer(framed("switch"))).sync();
            awaitDelivered(clear, 1);
            peer.writeAndFlush(Unpooled.wrappedBuffer(framed("behind"))).sync();
            awaitDelivered(clear, 2);
            awaitTheListenerReturned(acceptor, mode, listenerThread.get());
            final PhaseId target = move == Move.A_DECLINED_REQUEST ? HELLO : LOGIN;
            final Runnable handover =
                    () -> handOver(acceptor, connection.get(), way, failures, refusal, handoverRan);
            // The event loop is kept busy while the move is asked for and the handover is queued, so
            // that the handover waits right behind the move whichever thread is faster. That is the
            // order in which the move would have bound it.
            final CountDownLatch busy = new CountDownLatch(1);
            final CountDownLatch release = new CountDownLatch(1);
            acceptor.eventLoop().execute(() -> {
                busy.countDown();
                awaitQuietly(release);
            });
            assertThat(busy.await(WAIT, TimeUnit.SECONDS)).as("the event loop is busy").isTrue();
            try {
                switch (move) {
                    case REQUEST_PHASE, REQUEST_PHASE_OUT_OF_A_DECLARED_PHASE, A_DECLINED_REQUEST -> {
                        connection.get().requestPhase(target);
                        acceptor.eventLoop().execute(handover);
                    }
                    case SEND_AND_REQUEST_PHASE -> {
                        connection.get().sendAndRequestPhase(new Hello("ack"), LOGIN);
                        acceptor.eventLoop().execute(handover);
                    }
                    case A_TASK_ENTERS_THE_PHASE -> acceptor.eventLoop().execute(() -> {
                        connection.get().enterPhase(LOGIN);
                        handover.run();
                    });
                }
            } finally {
                release.countDown();
            }
            final boolean ran = handoverRan.get(WAIT, TimeUnit.SECONDS);
            assertThat(ran)
                    .as("a handover after 'behind' was handled in the clear goes ahead; clear=%s, failures=%s",
                            clear, failures)
                    .isFalse();
            assertThat(refusal.get())
                    .as("the handover is refused with its own code")
                    .isInstanceOfSatisfying(ProtocolViolationException.class, refused ->
                            assertThat(refused.code()).isEqualTo(Diagnostics.PLAINTEXT_PIGGY_BACKED_ON_A_HANDOVER));
            assertThat(clear).as("handled in the clear before the move")
                    .containsExactly("hello:switch", "hello:behind");
            assertThat(acceptor.closeFuture().await(WAIT, TimeUnit.SECONDS)).as("the acceptor closed").isTrue();
        } finally {
            peer.close().sync();
            acceptor.close().sync();
            listening.close().sync();
            connex.shutdownOffloadedDelivery().await(WAIT, TimeUnit.SECONDS);
        }
    }

    // The handover as an application makes it, on the event loop: through CryptoInstaller, or with
    // its own SslHandler and the check CryptoInstaller runs. It ran if nothing refused it; what refused
    // it is kept.
    private static void handOver(final @NotNull Channel acceptor, final @NotNull Connection connection,
                                 final @NotNull Handover way,
                                 final @NotNull List<String> failures,
                                 final @NotNull AtomicReference<RuntimeException> refusal,
                                 final @NotNull CompletableFuture<Boolean> handoverRan) {
        try {
            if (way == Handover.CRYPTO_INSTALLER) {
                CryptoInstaller.handOverBeforeEntering(acceptor, connection, PLAY,
                        handover -> PLAY.equals(handover.entering())
                                ? acceptorStage.handoverAt(new CryptoHandover(null, PLAY,
                                        handover.remoteAddress(), CryptoHandover.Role.ACCEPTOR))
                                : null,
                        CryptoHandover.Role.ACCEPTOR);
            } else {
                acceptor.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER,
                        acceptorTls.newHandler(acceptor.alloc()));
                ConnexChannel.refusePlaintextPiggyBackedOnAHandover(acceptor);
            }
            connection.enterPhase(PLAY);
            handoverRan.complete(true);
        } catch (final RuntimeException refused) {
            failures.add("handover: " + refused.getMessage());
            refusal.set(refused);
            handoverRan.complete(false);
        }
    }

    private static void awaitQuietly(final @NotNull CountDownLatch latch) {
        try {
            latch.await(WAIT, TimeUnit.SECONDS);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void awaitDelivered(final @NotNull List<String> clear, final int count) {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT);
        while (clear.size() < count) {
            assertThat(System.nanoTime()).as("%d packet(s) delivered: %s", count, clear).isLessThan(until);
            Thread.onSpinWait();
        }
    }

    // Returns once the listener of "behind" has returned, so that no listener call of the connection
    // is running when the move is asked for. On the event loop a round trip through it says so; the
    // offload thread has returned from the listener once it waits for its next task.
    private static void awaitTheListenerReturned(final @NotNull Channel acceptor, final @NotNull DispatchMode mode,
                                                 final @NotNull Thread listenerThread) throws Exception {
        if (mode == DispatchMode.EVENT_LOOP) {
            acceptor.eventLoop().submit(() -> { }).get(WAIT, TimeUnit.SECONDS);
            return;
        }
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT);
        while (true) {
            final Thread.State state = listenerThread.getState();
            if (state == Thread.State.WAITING || state == Thread.State.TIMED_WAITING) {
                return;
            }
            assertThat(System.nanoTime()).as("the offload thread is idle, now %s", state).isLessThan(until);
            Thread.onSpinWait();
        }
    }

    private static @NotNull Protocol protocol(final @NotNull DispatchMode mode, final boolean helloDeclared) {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(HELLO, PhaseAttributes.defaults().withDispatchMode(mode))
                .declarePhase(LOGIN, PhaseAttributes.defaults())
                .declarePhase(PLAY, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declareInitialPhase(HELLO)
                .declareTransition(HELLO, LOGIN)
                .declareTransition(LOGIN, PLAY);
        if (helloDeclared) {
            registry.declareTransition(HELLO, PLAY);
        }
        return registry
                .register(HELLO, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(HELLO, PacketDirection.TO_INITIATOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, ID, Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    /** Releases what reaches the end of a pipeline, and records and closes on a failure. */
    private static final class Closing extends ChannelInboundHandlerAdapter {

        private final List<String> failures;

        Closing(final @NotNull List<String> failures) {
            this.failures = failures;
        }

        @Override
        public void channelRead(final ChannelHandlerContext ctx, final Object message) {
            ReferenceCountUtil.release(message);
        }

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            this.failures.add(String.valueOf(cause.getMessage()));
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
