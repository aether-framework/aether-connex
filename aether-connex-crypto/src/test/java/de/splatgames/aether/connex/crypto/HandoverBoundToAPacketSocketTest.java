package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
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
import io.netty.util.concurrent.Promise;
import io.netty.util.concurrent.SingleThreadEventExecutor;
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
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An encryption handover is bound to one packet, and nothing the peer sent behind that packet reaches
 * a listener of the plaintext phase. These tests take the handovers that nothing bound to a packet
 * before, on the NIO, epoll and local transports and with the phase of the switch packet in either
 * dispatch mode.
 *
 * <p>Two outcomes are checked. Where the framework learns in time that a move or a handover is
 * coming - the callback of a custom policy queued it, or another thread asked for the holding phase
 * while the listener waited - what the peer sent behind the switch packet is held back and refused
 * undelivered, and a peer that sent nothing more is handed over. Where it cannot learn it - the
 * handover is made after the listener returned, from another thread, a timer or a future notified
 * later, or out of a phase without a declared transition into an encrypted phase - the handover is
 * refused whatever the peer sent, so the same bytes of the peer are judged the same way in every run.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HandoverBoundToAPacketSocketTest {

    private static final PhaseId HELLO = PhaseId.of("hello");

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int HELLO_ID = 0x00;

    private static final int UNREGISTERED_ID = 0x07;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int SWITCH_FRAME_LENGTH = 9;

    private static final int READS_PER_PASS = 16;

    private static final int WAIT_SECONDS = 30;

    private static final int TRIALS = 5;

    private static final long TIMER_MILLIS = 50L;

    private static final AtomicInteger LOCAL_ADDRESSES = new AtomicInteger();

    private static TlsCryptoStage acceptorTls;

    private EventLoopGroup loops;

    // Set by the cases in which the handover is not the business of the listener of the switch
    // packet: the listener of HELLO to install in place of the one that switches.
    private Function<Channel, HelloListener> bystander;

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor("correct.example");
        acceptorTls = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());
    }

    @AfterEach
    void stopTheLoops() throws Exception {
        if (this.loops != null) {
            this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    enum Transport {
        NIO,
        /** On Linux, where it must be available; skipped elsewhere. */
        EPOLL,
        /** Where the kernel offers io_uring; skipped where it does not. */
        IO_URING,
        LOCAL
    }

    /**
     * How the handover comes about. The first four are refused whatever the peer sent; behind the
     * last three the packets of the peer are held back.
     */
    enum Way {
        ANOTHER_THREAD_QUEUES_IT_AFTER_THE_LISTENER_RETURNED(false, false),
        A_TIMER_THE_LISTENER_SET_MAKES_IT(false, false),
        A_FUTURE_NOTIFIED_AFTER_THE_LISTENER_RETURNED_MAKES_IT(false, false),
        THE_LISTENER_QUEUES_IT_IN_A_PHASE_WITHOUT_THE_DECLARATION(false, false),
        THE_CALLBACK_OF_A_CUSTOM_POLICY_QUEUES_IT(true, false),
        ANOTHER_THREAD_REQUESTS_THE_PHASE_WHILE_THE_LISTENER_WAITS(true, true),
        ANOTHER_THREAD_SENDS_AND_REQUESTS_WHILE_THE_LISTENER_WAITS(true, true);

        private final boolean holdsBack;

        private final boolean movesThroughLogin;

        Way(final boolean holdsBack, final boolean movesThroughLogin) {
            this.holdsBack = holdsBack;
            this.movesThroughLogin = movesThroughLogin;
        }
    }

    enum Read {
        THE_SAME_WRITE,
        THE_NEXT_READ
    }

    static Stream<Arguments> refused() {
        final List<Arguments> cases = new ArrayList<>();
        for (final Transport transport : Transport.values()) {
            for (final DispatchMode mode : DispatchMode.values()) {
                for (final Way way : Way.values()) {
                    if (!way.holdsBack) {
                        cases.add(Arguments.of(transport, mode, way));
                    }
                }
            }
        }
        return cases.stream();
    }

    static Stream<Arguments> heldBack() {
        final List<Arguments> cases = new ArrayList<>();
        for (final Transport transport : Transport.values()) {
            for (final DispatchMode mode : DispatchMode.values()) {
                for (final Way way : Way.values()) {
                    if (way.holdsBack) {
                        cases.add(Arguments.of(transport, mode, way));
                    }
                }
            }
        }
        return cases.stream();
    }

    static Stream<Arguments> heldBackWithARead() {
        final List<Arguments> cases = new ArrayList<>();
        heldBack().forEach(held -> {
            for (final Read read : Read.values()) {
                if (read != Read.THE_NEXT_READ || held.get()[0] != Transport.LOCAL) {
                    cases.add(Arguments.of(held.get()[0], held.get()[1], held.get()[2], read));
                }
            }
        });
        return cases.stream();
    }

    /**
     * The peer sends the switch packet and nothing more. The handover is made where no packet binds
     * it, so it is refused with {@code AC3006} and the connection ends - in every run, not only when
     * the peer happened to send more.
     */
    @ParameterizedTest(name = "{0}, hello {1}: {2}")
    @MethodSource("refused")
    void aHandoverThatNoPacketBindsIsRefusedWhateverThePeerSent(final @NotNull Transport transport,
                                                                 final @NotNull DispatchMode mode,
                                                                 final @NotNull Way way) throws Exception {
        startTheLoops(transport);
        final AtomicReference<Runnable> callback = new AtomicReference<>();
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode, way, callback),
                PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, transport, way, Read.THE_SAME_WRITE, callback);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(HELLO_ID, "switch"))).sync();
                    ends.listenerReturned().get(WAIT_SECONDS, TimeUnit.SECONDS);
                    if (way == Way.ANOTHER_THREAD_QUEUES_IT_AFTER_THE_LISTENER_RETURNED) {
                        awaitReadingAgain(ends.acceptor());
                        ends.acceptor().eventLoop().execute(ends.handover());
                    } else if (way == Way.A_FUTURE_NOTIFIED_AFTER_THE_LISTENER_RETURNED_MAKES_IT) {
                        awaitReadingAgain(ends.acceptor());
                        ends.later().get().trySuccess(null);
                    }

                    assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the handover went ahead").isFalse();
                    assertThat(ends.acceptor().closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the connection ends").isTrue();
                    assertThat(ends.failures()).as("what the pipeline was told")
                            .anySatisfy(failure -> assertThat(failure).contains("AC3006"));
                    assertThat(ends.clear()).as("delivered in the clear").isEmpty();
                } finally {
                    ends.close();
                }
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    /**
     * The peer sends the switch packet and a packet behind it. The packet behind reaches no
     * listener, neither of the phase being left nor of the phase entered, and the connection ends.
     */
    @ParameterizedTest(name = "{0}, hello {1}: {2}, the packet behind in {3}")
    @MethodSource("heldBackWithARead")
    void aPacketBehindTheSwitchPacketReachesNoListener(final @NotNull Transport transport,
                                                       final @NotNull DispatchMode mode,
                                                       final @NotNull Way way,
                                                       final @NotNull Read read) throws Exception {
        packetBehindTheSwitchPacketReachesNoListener(transport, mode, way, read, false);
    }

    /**
     * As {@link #aPacketBehindTheSwitchPacketReachesNoListener}, with the phase of the switch packet
     * declared {@code withDeliveryAfterClose(true)}: a packet behind it is not skipped for the close
     * of the channel, so only its refusal keeps it from a listener.
     */
    @ParameterizedTest(name = "{0}, hello {1}: {2}, the packet behind in {3}")
    @MethodSource("heldBackWithARead")
    void aPacketBehindTheSwitchPacketReachesNoListenerAlsoWhereItIsKeptAfterTheClose(
            final @NotNull Transport transport, final @NotNull DispatchMode mode, final @NotNull Way way,
            final @NotNull Read read) throws Exception {
        packetBehindTheSwitchPacketReachesNoListener(transport, mode, way, read, true);
    }

    private void packetBehindTheSwitchPacketReachesNoListener(final @NotNull Transport transport,
                                                              final @NotNull DispatchMode mode,
                                                              final @NotNull Way way,
                                                              final @NotNull Read read,
                                                              final boolean keptAfterTheClose) throws Exception {
        startTheLoops(transport);
        final AtomicReference<Runnable> callback = new AtomicReference<>();
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode, way, callback, keptAfterTheClose),
                PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final List<Ends> all = new ArrayList<>();
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, transport, way, read, callback);
                all.add(ends);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(
                            framed(switchId(way), "switch"), framed(HELLO_ID, "behind"))).sync();

                    final boolean wentAhead = ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS);
                    assertThat(ends.clear())
                            .as("delivered in the clear by the time the handover ran, which went ahead: %s",
                                    wentAhead)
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
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
        for (final Ends ends : all) {
            assertThat(ends.clear()).as("delivered in the clear").isEmpty();
            assertThat(ends.encrypted()).as("delivered in the encrypted phase").isEmpty();
        }
    }

    /**
     * The peer sends the switch packet and waits. The handover goes ahead: holding back costs a peer
     * that keeps to the protocol nothing.
     */
    @ParameterizedTest(name = "{0}, hello {1}: {2}")
    @MethodSource("heldBack")
    void aPeerThatSendsNothingBehindTheSwitchPacketIsHandedOver(final @NotNull Transport transport,
                                                                final @NotNull DispatchMode mode,
                                                                final @NotNull Way way) throws Exception {
        startTheLoops(transport);
        final AtomicReference<Runnable> callback = new AtomicReference<>();
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode, way, callback),
                PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, transport, way, Read.THE_SAME_WRITE, callback);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(switchId(way), "switch"))).sync();

                    assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the handover went ahead, failures: %s", ends.failures()).isTrue();
                    assertThat(ends.clear()).as("delivered in the clear").isEmpty();
                } finally {
                    ends.close();
                }
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    static Stream<Arguments> transportsAndModes() {
        return Stream.of(Transport.values())
                .flatMap(transport -> Stream.of(DispatchMode.values()).map(mode -> Arguments.of(transport, mode)));
    }

    /**
     * The listener of the switch packet returns and queues nothing. Another thread queues the
     * handover later, after the listener of a later packet has returned, while the connection is
     * still paused behind that packet. The handover is refused: it was queued after that listener
     * returned, so it runs behind the end of that packet's pause.
     */
    @ParameterizedTest(name = "{0}, hello {1}")
    @MethodSource("transportsAndModes")
    void aHandoverQueuedAfterTheListenerOfALaterPacketReturnedIsRefused(final @NotNull Transport transport,
                                                                        final @NotNull DispatchMode mode)
            throws Exception {
        startTheLoops(transport);
        final AtomicReference<Runnable> callback = new AtomicReference<>();
        final Way way = Way.ANOTHER_THREAD_QUEUES_IT_AFTER_THE_LISTENER_RETURNED;
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode, way, callback),
                PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final List<String> handled = new CopyOnWriteArrayList<>();
                final CountDownLatch switchHandled = new CountDownLatch(1);
                final CountDownLatch theLoopIsHeld = new CountDownLatch(1);
                final CountDownLatch theHandoverIsQueued = new CountDownLatch(1);
                this.bystander = channel -> packet -> {
                    handled.add(packet.name());
                    if ("switch".equals(packet.name())) {
                        switchHandled.countDown();
                    } else {
                        // Keeps the event loop from running what is queued behind this task until
                        // the test has queued the handover there.
                        channel.eventLoop().execute(() -> {
                            theLoopIsHeld.countDown();
                            await(theHandoverIsQueued);
                        });
                    }
                };
                final Ends ends = connect(connex, transport, way, Read.THE_SAME_WRITE, callback);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(HELLO_ID, "switch"))).sync();
                    await(switchHandled);
                    awaitReadingAgain(ends.acceptor());
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(HELLO_ID, "later"))).sync();
                    await(theLoopIsHeld);
                    // The listener of the later packet has returned once the end of its pause waits
                    // on the event loop, behind the task that holds the loop.
                    awaitATaskWaitingOn(ends.acceptor());
                    ends.acceptor().eventLoop().execute(ends.handover());
                    theHandoverIsQueued.countDown();

                    assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the handover went ahead").isFalse();
                    assertThat(ends.acceptor().closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the connection ends").isTrue();
                    assertThat(ends.failures()).as("what the pipeline was told")
                            .anySatisfy(failure -> assertThat(failure).contains("AC3006"));
                    assertThat(handled).containsExactly("switch", "later");
                } finally {
                    ends.close();
                }
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    /**
     * What a handover of another thread is bound to. The listener of the switch packet returns and
     * queues nothing; another thread queues the handover while the listener of a later packet is
     * running. Nothing tells that handover from one the running listener queued itself, so it is the
     * handover of the later packet: it goes ahead, and the later packet was handled in the clear.
     * An application must not let another thread queue the handover.
     */
    @ParameterizedTest(name = "{0}, hello {1}")
    @MethodSource("transportsAndModes")
    void aHandoverAnotherThreadQueuesWhileALaterListenerRunsIsBoundToThatPacket(
            final @NotNull Transport transport, final @NotNull DispatchMode mode) throws Exception {
        startTheLoops(transport);
        final AtomicReference<Runnable> callback = new AtomicReference<>();
        final Way way = Way.ANOTHER_THREAD_QUEUES_IT_AFTER_THE_LISTENER_RETURNED;
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode, way, callback),
                PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final List<String> handled = new CopyOnWriteArrayList<>();
                final CountDownLatch switchHandled = new CountDownLatch(1);
                final CountDownLatch theListenerRuns = new CountDownLatch(1);
                final CountDownLatch theHandoverIsQueued = new CountDownLatch(1);
                this.bystander = channel -> packet -> {
                    handled.add(packet.name());
                    if ("switch".equals(packet.name())) {
                        switchHandled.countDown();
                    } else {
                        theListenerRuns.countDown();
                        await(theHandoverIsQueued);
                    }
                };
                final Ends ends = connect(connex, transport, way, Read.THE_SAME_WRITE, callback);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(HELLO_ID, "switch"))).sync();
                    await(switchHandled);
                    awaitReadingAgain(ends.acceptor());
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(HELLO_ID, "later"))).sync();
                    await(theListenerRuns);
                    ends.acceptor().eventLoop().execute(ends.handover());
                    theHandoverIsQueued.countDown();

                    assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the handover went ahead, failures: %s", ends.failures()).isTrue();
                    assertThat(handled).containsExactly("switch", "later");
                } finally {
                    ends.close();
                }
            }
        } finally {
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private static void await(final @NotNull CountDownLatch latch) {
        try {
            if (!latch.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Waited " + WAIT_SECONDS + " seconds in vain.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting.", interrupted);
        }
    }

    // Returns once a task waits on the acceptor's event loop. The loop is held by a task of the
    // test meanwhile, so the count only grows.
    private static void awaitATaskWaitingOn(final @NotNull Channel acceptor) {
        final SingleThreadEventExecutor loop = (SingleThreadEventExecutor) acceptor.eventLoop();
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (loop.pendingTasks() == 0) {
            assertThat(System.nanoTime()).as("the end of the pause is queued").isLessThan(until);
            Thread.onSpinWait();
        }
    }

    private void startTheLoops(final @NotNull Transport transport) {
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
    }

    // Returns once the acceptor reads again: the pause behind the switch packet is over. Each round
    // waits for the event loop itself, so nothing here is a guess about time.
    private static void awaitReadingAgain(final @NotNull Channel acceptor) throws Exception {
        final long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (!acceptor.eventLoop().submit(() -> acceptor.config().isAutoRead()).get(WAIT_SECONDS, TimeUnit.SECONDS)) {
            assertThat(System.nanoTime()).as("the acceptor reads again").isLessThan(until);
        }
        acceptor.eventLoop().submit(() -> { }).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static int switchId(final @NotNull Way way) {
        return way == Way.THE_CALLBACK_OF_A_CUSTOM_POLICY_QUEUES_IT ? UNREGISTERED_ID : HELLO_ID;
    }

    private record Ends(@NotNull Channel listening, @NotNull Channel peer, @NotNull Channel acceptor,
                        @NotNull List<String> clear, @NotNull List<String> encrypted,
                        @NotNull List<String> failures, @NotNull CompletableFuture<Boolean> handoverRan,
                        @NotNull CompletableFuture<Boolean> listenerReturned, @NotNull Runnable handover,
                        @NotNull AtomicReference<Promise<Void>> later) {

        void close() throws Exception {
            this.peer.close().sync();
            this.acceptor.close().sync();
            this.listening.close().sync();
        }
    }

    private @NotNull Ends connect(final @NotNull ConnexChannel connex, final @NotNull Transport transport,
                                  final @NotNull Way way, final @NotNull Read read,
                                  final @NotNull AtomicReference<Runnable> callback) throws Exception {
        final List<String> clear = new CopyOnWriteArrayList<>();
        final List<String> encrypted = new CopyOnWriteArrayList<>();
        final List<String> failures = new CopyOnWriteArrayList<>();
        final CompletableFuture<Boolean> handoverRan = new CompletableFuture<>();
        final CompletableFuture<Boolean> listenerReturned = new CompletableFuture<>();
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final CompletableFuture<Runnable> handover = new CompletableFuture<>();
        final AtomicReference<Promise<Void>> later = new AtomicReference<>();
        final boolean sockets = transport != Transport.LOCAL;
        final Function<Channel, HelloListener> bystanding = this.bystander;
        final ServerBootstrap acceptor = new ServerBootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollServerSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringServerSocketChannel.class
                        : sockets ? NioServerSocketChannel.class : LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(final Channel channel) {
                        final Connection installed = connex.install(channel, (phase, connection) -> {
                            if (HELLO.equals(phase) && bystanding != null) {
                                return bystanding.apply(channel);
                            }
                            if (HELLO.equals(phase)) {
                                return new Switching(channel, connection, way, clear, handoverRan,
                                        listenerReturned, later);
                            }
                            if (LOGIN.equals(phase)) {
                                return (HelloListener) packet -> clear.add("login:" + packet.name());
                            }
                            return (HelloListener) packet -> encrypted.add(packet.name());
                        });
                        final Runnable made = () -> handOver(channel, installed, handoverRan);
                        handover.complete(made);
                        callback.set(() -> channel.eventLoop().execute(made));
                        channel.pipeline().addLast(new Closing(failures));
                        acceptorEnd.complete(channel);
                    }
                });
        if (read == Read.THE_NEXT_READ) {
            acceptor.childOption(ChannelOption.RECVBUF_ALLOCATOR,
                    new FixedRecvByteBufAllocator(SWITCH_FRAME_LENGTH).maxMessagesPerRead(READS_PER_PASS));
        }
        final SocketAddress address = sockets ? new InetSocketAddress("127.0.0.1", 0)
                : new LocalAddress("bound-to-a-packet-" + LOCAL_ADDRESSES.incrementAndGet());
        final Channel listening = acceptor.bind(address).sync().channel();
        final Channel peer = new Bootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringSocketChannel.class
                        : sockets ? NioSocketChannel.class : LocalChannel.class)
                .handler(new Closing(new CopyOnWriteArrayList<>())).connect(listening.localAddress()).sync().channel();
        return new Ends(listening, peer, acceptorEnd.get(WAIT_SECONDS, TimeUnit.SECONDS), clear, encrypted,
                failures, handoverRan, listenerReturned, handover.get(WAIT_SECONDS, TimeUnit.SECONDS), later);
    }

    // The handover as an application makes it, on the event loop.
    private static void handOver(final @NotNull Channel channel, final @NotNull Connection connection,
                                 final @NotNull CompletableFuture<Boolean> handoverRan) {
        try {
            CryptoInstaller.handOverBeforeEntering(channel, connection, PLAY,
                    handover -> PLAY.equals(handover.entering())
                            ? acceptorTls.handoverAt(new CryptoHandover(null, PLAY,
                                    handover.remoteAddress(), CryptoHandover.Role.ACCEPTOR))
                            : null,
                    CryptoHandover.Role.ACCEPTOR);
            connection.enterPhase(PLAY);
            handoverRan.complete(true);
        } catch (final RuntimeException refused) {
            handoverRan.complete(false);
        }
    }

    private static final class Switching implements HelloListener {

        private final Channel channel;

        private final Connection connection;

        private final Way way;

        private final List<String> clear;

        private final CompletableFuture<Boolean> handoverRan;

        private final CompletableFuture<Boolean> returned;

        private final AtomicReference<Promise<Void>> later;

        Switching(final @NotNull Channel channel, final @NotNull Connection connection, final @NotNull Way way,
                  final @NotNull List<String> clear, final @NotNull CompletableFuture<Boolean> handoverRan,
                  final @NotNull CompletableFuture<Boolean> returned,
                  final @NotNull AtomicReference<Promise<Void>> later) {
            this.channel = channel;
            this.connection = connection;
            this.way = way;
            this.clear = clear;
            this.handoverRan = handoverRan;
            this.returned = returned;
            this.later = later;
        }

        @Override
        public void onHello(final Hello packet) {
            if (!"switch".equals(packet.name())) {
                this.clear.add("hello:" + packet.name());
                return;
            }
            try {
                final Runnable handover = () -> handOver(this.channel, this.connection, this.handoverRan);
                switch (this.way) {
                    case A_TIMER_THE_LISTENER_SET_MAKES_IT ->
                            this.channel.eventLoop().schedule(handover, TIMER_MILLIS, TimeUnit.MILLISECONDS);
                    case A_FUTURE_NOTIFIED_AFTER_THE_LISTENER_RETURNED_MAKES_IT -> {
                        final Promise<Void> promise = this.channel.eventLoop().newPromise();
                        promise.addListener(notified -> handover.run());
                        this.later.set(promise);
                    }
                    case THE_LISTENER_QUEUES_IT_IN_A_PHASE_WITHOUT_THE_DECLARATION ->
                            this.channel.eventLoop().execute(handover);
                    case ANOTHER_THREAD_REQUESTS_THE_PHASE_WHILE_THE_LISTENER_WAITS -> {
                        CompletableFuture.runAsync(() -> this.connection.requestPhase(LOGIN))
                                .get(WAIT_SECONDS, TimeUnit.SECONDS);
                        this.channel.eventLoop().execute(handover);
                    }
                    case ANOTHER_THREAD_SENDS_AND_REQUESTS_WHILE_THE_LISTENER_WAITS -> {
                        CompletableFuture.runAsync(
                                        () -> this.connection.sendAndRequestPhase(new Hello("ack"), LOGIN))
                                .get(WAIT_SECONDS, TimeUnit.SECONDS);
                        this.channel.eventLoop().execute(handover);
                    }
                    default -> {
                        // The handover is made by the test, after this listener has returned.
                    }
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("The listener was interrupted.", interrupted);
            } catch (final ExecutionException | TimeoutException failed) {
                throw new IllegalStateException("The move into login failed.", failed);
            } finally {
                this.returned.complete(true);
            }
        }
    }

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

    // HELLO is the phase of the switch packet. With the declaration it leads into PLAY, declared
    // ENCRYPTED, directly or through LOGIN; without it PLAY is a plaintext phase like HELLO.
    private static @NotNull Protocol protocol(final @NotNull DispatchMode mode, final @NotNull Way way,
                                              final @NotNull AtomicReference<Runnable> callback) {
        return protocol(mode, way, callback, false);
    }

    // As above, with HELLO declared withDeliveryAfterClose(keptAfterTheClose).
    private static @NotNull Protocol protocol(final @NotNull DispatchMode mode, final @NotNull Way way,
                                              final @NotNull AtomicReference<Runnable> callback,
                                              final boolean keptAfterTheClose) {
        final boolean declared = way != Way.THE_LISTENER_QUEUES_IT_IN_A_PHASE_WITHOUT_THE_DECLARATION;
        PhaseAttributes hello = PhaseAttributes.defaults().withDispatchMode(mode)
                .withDeliveryAfterClose(keptAfterTheClose);
        if (way == Way.THE_CALLBACK_OF_A_CUSTOM_POLICY_QUEUES_IT) {
            hello = hello.withPolicy(UnexpectedPacketPolicy.custom(context -> callback.get().run()));
        }
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(HELLO, hello)
                .declarePhase(PLAY, declared
                        ? PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED)
                        : PhaseAttributes.defaults())
                .declareInitialPhase(HELLO);
        if (way.movesThroughLogin) {
            registry.declarePhase(LOGIN, PhaseAttributes.defaults())
                    .declareTransition(HELLO, LOGIN)
                    .declareTransition(LOGIN, PLAY)
                    .register(LOGIN, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                            new HelloCodec());
        } else {
            registry.declareTransition(HELLO, PLAY);
        }
        return registry
                .register(HELLO, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .register(HELLO, PacketDirection.TO_INITIATOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .build();
    }

    private static byte[] framed(final int id, final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        final ByteBuf frame = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(body).writeVarInt(id);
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
