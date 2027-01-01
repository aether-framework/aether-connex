package de.splatgames.aether.connex.crypto;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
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
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * An encryption handover that the application makes itself, through the public seam and without
 * {@link CryptoInstaller}: it puts its own TLS handler under
 * {@link PipelineSlots#ENCRYPTION_HANDOVER} and calls
 * {@link ConnexChannel#refusePlaintextPiggyBackedOnAHandover(Channel)}, as the documentation of that
 * method shows. On the NIO, epoll and local transports, with the phase of the switch packet in either
 * dispatch mode.
 *
 * <p>The security model (G7) covers every handover made with that check, and the tests pin what it
 * says:
 * <ul>
 *   <li>"No packet the peer sent after the switch packet reaches a listener before the handover has
 *       run", for a handover made by the listener of the switch packet during the read, or queued by
 *       it before it returns with {@code execute} or {@code submit}, in a plaintext phase with a
 *       declared transition into a phase declared {@code ENCRYPTED}: the phase the switch packet
 *       arrived in, or one the listener asked for with {@code requestPhase} before it returned.</li>
 *   <li>"Packets behind the switch packet are held back. The handover refuses the connection with
 *       {@code AC3006} and discards them undelivered."</li>
 *   <li>"Every other handover made on such a connection after a packet was handed to a listener [...]
 *       is refused with {@code AC3006}": one queued by another thread after the listener returned,
 *       one made by a task queued with {@code schedule}, and one queued out of a plaintext phase
 *       without the declaration.</li>
 *   <li>A peer that sends nothing behind the switch packet is handed over.</li>
 * </ul>
 *
 * <p>{@link HandoverBoundToAPacketSocketTest} takes the same shapes through {@link CryptoInstaller};
 * {@code HandoverOutsideAListenerCallTest} calls the seam on an embedded channel, with no TLS handler
 * and no peer.
 */
@Timeout(value = 300, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class HandoverThroughTheSeamSocketTest {

    private static final PhaseId HELLO = PhaseId.of("seam-hello");

    private static final PhaseId LOGIN = PhaseId.of("seam-login");

    private static final PhaseId PLAY = PhaseId.of("seam-play");

    private static final int HELLO_ID = 0x00;

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int WAIT_SECONDS = 30;

    private static final int TRIALS = 3;

    private static final long TIMER_MILLIS = 50L;

    private static final String SWITCH = "switch";

    private static final AtomicInteger LOCAL_ADDRESSES = new AtomicInteger();

    private static SslContext acceptorTls;

    private EventLoopGroup loops;

    // Used by the way in which a task of the listener holds the event loop: counted down by that
    // task once it runs, and by the test once it has queued the handover.
    private CountDownLatch theLoopIsHeld = new CountDownLatch(1);

    private CountDownLatch theHandoverIsQueued = new CountDownLatch(1);

    @BeforeAll
    static void issueACertificate() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor("correct.example");
        acceptorTls = SslContextBuilder.forServer(certificate.key(), certificate.cert()).build();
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
     * How the handover comes about. The first four bind it to the switch packet; the last three
     * bind it to no packet.
     */
    enum Way {
        THE_LISTENER_MAKES_IT_DURING_THE_READ(true, true),
        THE_LISTENER_QUEUES_IT_WITH_EXECUTE(true, true),
        THE_LISTENER_QUEUES_IT_WITH_SUBMIT(true, true),
        // HELLO has no transition into an encrypted phase here; LOGIN, which the listener asks for
        // with requestPhase before it queues the handover, has one.
        THE_LISTENER_REQUESTS_THE_HOLDING_PHASE_AND_QUEUES_IT(true, true),
        ANOTHER_THREAD_QUEUES_IT_AFTER_THE_LISTENER_RETURNED(false, true),
        A_TIMER_THE_LISTENER_SET_MAKES_IT(false, true),
        THE_LISTENER_QUEUES_IT_IN_A_PHASE_WITHOUT_THE_DECLARATION(false, false),
        // Taken only by its own test: the listener queues a task that holds the event loop until the
        // test has queued the handover from another thread.
        ANOTHER_THREAD_QUEUES_IT_WHILE_A_TASK_OF_THE_LISTENER_HOLDS_THE_LOOP(false, true);

        private final boolean bound;

        private final boolean declared;

        Way(final boolean bound, final boolean declared) {
            this.bound = bound;
            this.declared = declared;
        }

        boolean movesThroughLogin() {
            return this == THE_LISTENER_REQUESTS_THE_HOLDING_PHASE_AND_QUEUES_IT;
        }

        // The listener of an offloaded phase is not on the event loop, where the seam must be called.
        boolean runsIn(final @NotNull DispatchMode mode) {
            return this != THE_LISTENER_MAKES_IT_DURING_THE_READ || mode == DispatchMode.EVENT_LOOP;
        }
    }

    static Stream<Arguments> bound() {
        return cases(true);
    }

    static Stream<Arguments> unbound() {
        return cases(false);
    }

    private static Stream<Arguments> cases(final boolean bound) {
        final List<Arguments> cases = new ArrayList<>();
        for (final Transport transport : Transport.values()) {
            for (final DispatchMode mode : DispatchMode.values()) {
                for (final Way way : Way.values()) {
                    if (way.bound == bound && way.runsIn(mode)
                            && way != Way.ANOTHER_THREAD_QUEUES_IT_WHILE_A_TASK_OF_THE_LISTENER_HOLDS_THE_LOOP) {
                        cases.add(Arguments.of(transport, mode, way));
                    }
                }
            }
        }
        return cases.stream();
    }

    /**
     * The peer sends the switch packet and nothing more. The handover is bound to the switch packet,
     * so it goes ahead and the connection stays open.
     */
    @ParameterizedTest(name = "{0}, hello {1}: {2}")
    @MethodSource("bound")
    void aHandoverBoundToTheSwitchPacketGoesAheadForAPeerThatSentNothingBehindIt(
            final @NotNull Transport transport, final @NotNull DispatchMode mode, final @NotNull Way way)
            throws Exception {
        startTheLoops(transport);
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(mode, way), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, transport, way);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(SWITCH))).sync();

                    assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the handover went ahead, failures: %s", ends.failures()).isTrue();
                    assertThat(ends.acceptor().isOpen()).as("the connection is open").isTrue();
                    assertThat(ends.failures()).as("what the pipeline was told").isEmpty();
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
     * The peer sends the switch packet and a packet behind it in one write. The packet behind
     * reaches no listener, neither of the plaintext phase nor of the encrypted phase, and the
     * connection ends. Where the handover is queued, the packet behind is held back and the handover
     * refuses it with {@code AC3006}; on the local transport, where one write is one read, that is
     * the only outcome. A packet behind that a socket delivered only after the handover reaches the
     * TLS handler, which refuses it as no TLS record.
     */
    @ParameterizedTest(name = "{0}, hello {1}: {2}")
    @MethodSource("bound")
    void aPacketBehindTheSwitchPacketReachesNoListener(final @NotNull Transport transport,
                                                       final @NotNull DispatchMode mode,
                                                       final @NotNull Way way) throws Exception {
        packetBehindTheSwitchPacketReachesNoListener(transport, mode, way, false);
    }

    /**
     * As {@link #aPacketBehindTheSwitchPacketReachesNoListener}, with the phase of the switch packet
     * declared {@code withDeliveryAfterClose(true)}: a packet behind it is not skipped for the close
     * of the channel, so only its refusal keeps it from a listener.
     */
    @ParameterizedTest(name = "{0}, hello {1}: {2}")
    @MethodSource("bound")
    void aPacketBehindTheSwitchPacketReachesNoListenerAlsoWhereItIsKeptAfterTheClose(
            final @NotNull Transport transport, final @NotNull DispatchMode mode, final @NotNull Way way)
            throws Exception {
        packetBehindTheSwitchPacketReachesNoListener(transport, mode, way, true);
    }

    private void packetBehindTheSwitchPacketReachesNoListener(final @NotNull Transport transport,
                                                              final @NotNull DispatchMode mode,
                                                              final @NotNull Way way,
                                                              final boolean keptAfterTheClose) throws Exception {
        startTheLoops(transport);
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol(mode, way, keptAfterTheClose),
                PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        final List<Ends> all = new ArrayList<>();
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, transport, way);
                all.add(ends);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(SWITCH), framed("behind"))).sync();

                    final boolean wentAhead = ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS);
                    assertThat(ends.clear())
                            .as("delivered in the clear by the time the handover ran, which went ahead: %s",
                                    wentAhead)
                            .isEmpty();
                    assertThat(ends.acceptor().closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the connection ends").isTrue();
                    if (!wentAhead) {
                        assertThat(ends.failures()).as("what the pipeline was told")
                                .anySatisfy(failure -> assertThat(failure).contains("AC3006"));
                    }
                    if (transport == Transport.LOCAL && way != Way.THE_LISTENER_MAKES_IT_DURING_THE_READ) {
                        assertThat(wentAhead).as("the handover refused the packet held back").isFalse();
                    }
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
     * The peer sends the switch packet and nothing more. The handover is bound to no packet, so it is
     * refused with {@code AC3006} and the connection ends, whatever the peer sent.
     */
    @ParameterizedTest(name = "{0}, hello {1}: {2}")
    @MethodSource("unbound")
    void aHandoverBoundToNoPacketIsRefusedWhateverThePeerSent(final @NotNull Transport transport,
                                                              final @NotNull DispatchMode mode,
                                                              final @NotNull Way way) throws Exception {
        startTheLoops(transport);
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(mode, way), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                final Ends ends = connect(connex, transport, way);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(SWITCH))).sync();
                    ends.listenerReturned().get(WAIT_SECONDS, TimeUnit.SECONDS);
                    if (way == Way.ANOTHER_THREAD_QUEUES_IT_AFTER_THE_LISTENER_RETURNED) {
                        awaitReadingAgain(ends.acceptor());
                        ends.acceptor().eventLoop().execute(ends.handover());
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

    static Stream<Arguments> transportsAndModes() {
        return Stream.of(Transport.values())
                .flatMap(transport -> Stream.of(DispatchMode.values()).map(mode -> Arguments.of(transport, mode)));
    }

    /**
     * The listener of the switch packet queues a task that holds the event loop, and returns. While
     * that task holds the loop, and so while the connection has not read again since the switch
     * packet, another thread queues the handover. It was made after the listener of the switch packet
     * returned, from another thread, so it is refused with {@code AC3006}, "also while the connection
     * has paused".
     */
    @ParameterizedTest(name = "{0}, hello {1}")
    @MethodSource("transportsAndModes")
    void aHandoverAnotherThreadQueuesAfterTheListenerReturnedIsRefusedBeforeReadingResumes(
            final @NotNull Transport transport, final @NotNull DispatchMode mode) throws Exception {
        startTheLoops(transport);
        final Way way = Way.ANOTHER_THREAD_QUEUES_IT_WHILE_A_TASK_OF_THE_LISTENER_HOLDS_THE_LOOP;
        final ConnexChannel connex =
                ConnexChannel.forProtocol(protocol(mode, way), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH);
        try {
            for (int trial = 0; trial < TRIALS; trial++) {
                this.theLoopIsHeld = new CountDownLatch(1);
                this.theHandoverIsQueued = new CountDownLatch(1);
                final Ends ends = connect(connex, transport, way);
                try {
                    ends.peer().writeAndFlush(Unpooled.wrappedBuffer(framed(SWITCH))).sync();
                    ends.listenerReturned().get(WAIT_SECONDS, TimeUnit.SECONDS);
                    await(this.theLoopIsHeld);
                    // The listener has returned once what follows it waits on the event loop, behind
                    // the task that holds the loop.
                    awaitATaskWaitingOn(ends.acceptor());
                    ends.acceptor().eventLoop().execute(ends.handover());
                    this.theHandoverIsQueued.countDown();

                    assertThat(ends.handoverRan().get(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the handover went ahead").isFalse();
                    assertThat(ends.acceptor().closeFuture().await(WAIT_SECONDS, TimeUnit.SECONDS))
                            .as("the connection ends").isTrue();
                    assertThat(ends.failures()).as("what the pipeline was told")
                            .anySatisfy(failure -> assertThat(failure).contains("AC3006"));
                } finally {
                    this.theHandoverIsQueued.countDown();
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

    // Returns once a task waits on the acceptor's event loop. The loop is held by a task meanwhile,
    // so the count only grows.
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

    private record Ends(@NotNull Channel listening, @NotNull Channel peer, @NotNull Channel acceptor,
                        @NotNull List<String> clear, @NotNull List<String> encrypted,
                        @NotNull List<String> failures, @NotNull CompletableFuture<Boolean> handoverRan,
                        @NotNull CompletableFuture<Boolean> listenerReturned, @NotNull Runnable handover) {

        void close() throws Exception {
            this.peer.close().sync();
            this.acceptor.close().sync();
            this.listening.close().sync();
        }
    }

    private @NotNull Ends connect(final @NotNull ConnexChannel connex, final @NotNull Transport transport,
                                  final @NotNull Way way) throws Exception {
        final List<String> clear = new CopyOnWriteArrayList<>();
        final List<String> encrypted = new CopyOnWriteArrayList<>();
        final List<String> failures = new CopyOnWriteArrayList<>();
        final CompletableFuture<Boolean> handoverRan = new CompletableFuture<>();
        final CompletableFuture<Boolean> listenerReturned = new CompletableFuture<>();
        final CompletableFuture<Channel> acceptorEnd = new CompletableFuture<>();
        final CompletableFuture<Runnable> handover = new CompletableFuture<>();
        final boolean sockets = transport != Transport.LOCAL;
        final CountDownLatch held = this.theLoopIsHeld;
        final CountDownLatch queued = this.theHandoverIsQueued;
        final ServerBootstrap acceptor = new ServerBootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollServerSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringServerSocketChannel.class
                        : sockets ? NioServerSocketChannel.class : LocalServerChannel.class)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(final Channel channel) {
                        final Connection installed = connex.install(channel, (phase, connection) ->
                                HELLO.equals(phase)
                                        ? new Switching(channel, connection, way, clear, handoverRan,
                                                listenerReturned, held, queued)
                                        : LOGIN.equals(phase)
                                        ? (HelloListener) packet -> clear.add("login:" + packet.name())
                                        : (HelloListener) packet -> encrypted.add(packet.name()));
                        handover.complete(() -> handOver(channel, installed, handoverRan));
                        channel.pipeline().addLast(new Closing(failures));
                        acceptorEnd.complete(channel);
                    }
                });
        final SocketAddress address = sockets ? new InetSocketAddress("127.0.0.1", 0)
                : new LocalAddress("through-the-seam-" + LOCAL_ADDRESSES.incrementAndGet());
        final Channel listening = acceptor.bind(address).sync().channel();
        final Channel peer = new Bootstrap().group(this.loops)
                .channel(transport == Transport.EPOLL ? EpollSocketChannel.class
                        : transport == Transport.IO_URING ? IoUringSocketChannel.class
                        : sockets ? NioSocketChannel.class : LocalChannel.class)
                .handler(new Closing(new CopyOnWriteArrayList<>())).connect(listening.localAddress()).sync().channel();
        return new Ends(listening, peer, acceptorEnd.get(WAIT_SECONDS, TimeUnit.SECONDS), clear, encrypted,
                failures, handoverRan, listenerReturned, handover.get(WAIT_SECONDS, TimeUnit.SECONDS));
    }

    // The handover as an application that does it itself makes it, on the event loop: its own TLS
    // handler under the published slot, then the check, then the move into the next phase.
    private static void handOver(final @NotNull Channel channel, final @NotNull Connection connection,
                                 final @NotNull CompletableFuture<Boolean> handoverRan) {
        try {
            channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, acceptorTls.newHandler(channel.alloc()));
            ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel);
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

        private final CountDownLatch theLoopIsHeld;

        private final CountDownLatch theHandoverIsQueued;

        Switching(final @NotNull Channel channel, final @NotNull Connection connection, final @NotNull Way way,
                  final @NotNull List<String> clear, final @NotNull CompletableFuture<Boolean> handoverRan,
                  final @NotNull CompletableFuture<Boolean> returned, final @NotNull CountDownLatch theLoopIsHeld,
                  final @NotNull CountDownLatch theHandoverIsQueued) {
            this.theLoopIsHeld = theLoopIsHeld;
            this.theHandoverIsQueued = theHandoverIsQueued;
            this.channel = channel;
            this.connection = connection;
            this.way = way;
            this.clear = clear;
            this.handoverRan = handoverRan;
            this.returned = returned;
        }

        @Override
        public void onHello(final Hello packet) {
            if (!SWITCH.equals(packet.name())) {
                this.clear.add(packet.name());
                return;
            }
            try {
                final Runnable handover = () -> handOver(this.channel, this.connection, this.handoverRan);
                switch (this.way) {
                    case THE_LISTENER_MAKES_IT_DURING_THE_READ -> handover.run();
                    case THE_LISTENER_QUEUES_IT_WITH_EXECUTE,
                         THE_LISTENER_QUEUES_IT_IN_A_PHASE_WITHOUT_THE_DECLARATION ->
                            this.channel.eventLoop().execute(handover);
                    case THE_LISTENER_QUEUES_IT_WITH_SUBMIT -> this.channel.eventLoop().submit(handover);
                    case THE_LISTENER_REQUESTS_THE_HOLDING_PHASE_AND_QUEUES_IT -> {
                        this.connection.requestPhase(LOGIN);
                        this.channel.eventLoop().execute(handover);
                    }
                    case A_TIMER_THE_LISTENER_SET_MAKES_IT ->
                            this.channel.eventLoop().schedule(handover, TIMER_MILLIS, TimeUnit.MILLISECONDS);
                    case ANOTHER_THREAD_QUEUES_IT_WHILE_A_TASK_OF_THE_LISTENER_HOLDS_THE_LOOP ->
                            this.channel.eventLoop().execute(() -> {
                                this.theLoopIsHeld.countDown();
                                await(this.theHandoverIsQueued);
                            });
                    case ANOTHER_THREAD_QUEUES_IT_AFTER_THE_LISTENER_RETURNED -> {
                        // The handover is queued by the test, after this listener has returned.
                    }
                }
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
    private static @NotNull Protocol protocol(final @NotNull DispatchMode mode, final @NotNull Way way) {
        return protocol(mode, way, false);
    }

    // As above, with HELLO declared withDeliveryAfterClose(keptAfterTheClose).
    private static @NotNull Protocol protocol(final @NotNull DispatchMode mode, final @NotNull Way way,
                                              final boolean keptAfterTheClose) {
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(HELLO, PhaseAttributes.defaults().withDispatchMode(mode)
                        .withDeliveryAfterClose(keptAfterTheClose))
                .declarePhase(PLAY, way.declared
                        ? PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED)
                        : PhaseAttributes.defaults())
                .declareInitialPhase(HELLO);
        if (way.movesThroughLogin()) {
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
                .register(PLAY, PacketDirection.TO_ACCEPTOR, HELLO_ID, Hello.class, HelloListener.class,
                        new HelloCodec())
                .build();
    }

    private static byte @NotNull [] framed(final @NotNull String name) {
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
