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
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.SingleThreadEventLoop;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import io.netty.util.concurrent.EventExecutorGroup;
import io.netty.util.concurrent.Promise;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.net.InetSocketAddress;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Every way a listener can queue a late handover to TLS, against what the listeners of the packets
 * behind the switch packet do, over real loopback sockets, in both dispatch modes, with the peer's
 * switch packet and one or two packets behind it written at once.
 *
 * <p>Two things hold in every case. A packet behind the switch packet never reaches a listener while
 * the connection then goes on into TLS: either nothing behind it was delivered, or the connection was
 * refused. And on a covered way - in the listener itself, or queued before it returned with
 * {@code execute}, {@code submit}, {@code lazyExecute}, {@code executeAfterEventLoopIteration} or a
 * future listener notified on the loop - nothing behind the switch packet reaches a listener at all.
 * The listeners behind it that queue a task of their own, or take their time, are the ones that
 * open a pause of their own while a late handover runs.
 */
class LateHandoverDeferralSocketTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int MAX_FRAME_LENGTH = 1024;

    private static final int TRIALS = 2;

    private static final long WAIT_SECONDS = 10L;

    private static final long SETTLE_MILLIS = 60L;

    private static final long SLOW_MILLIS = 20L;

    private static final long OTHER_THREAD_MILLIS = 5L;

    private static final Map<DispatchMode, ConnexChannel> CONNEX = new EnumMap<>(DispatchMode.class);

    private static TlsCryptoStage acceptorTls;

    private static EventExecutorGroup elsewhere;

    private EventLoopGroup loops;

    @BeforeAll
    static void prepare() throws Exception {
        final TestCertificate certificate = TestCertificate.issuedFor("correct.example");
        acceptorTls = TlsCryptoStage.forAcceptor(certificate.key(), certificate.cert());
        elsewhere = new DefaultEventExecutorGroup(2);
        for (final DispatchMode mode : DispatchMode.values()) {
            CONNEX.put(mode, ConnexChannel.forProtocol(protocol(mode), PacketDirection.TO_ACCEPTOR,
                    MAX_FRAME_LENGTH));
        }
    }

    @AfterAll
    static void release() throws Exception {
        for (final ConnexChannel connex : CONNEX.values()) {
            connex.shutdownOffloadedDelivery().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
        elsewhere.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @BeforeEach
    void startTheLoops() {
        this.loops = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopTheLoops() throws Exception {
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    static Stream<Arguments> cases() {
        return Stream.of(DispatchMode.values()).flatMap(mode -> Stream.of(Way.values())
                .flatMap(way -> Stream.of(Behind.values())
                        .flatMap(behind -> Stream.of(1, 2).map(count -> Arguments.of(mode, way, behind, count)))));
    }

    @ParameterizedTest(name = "{0} {1} behind={2} n={3}")
    @MethodSource("cases")
    void nothingBehindTheSwitchPacketGoesOnIntoTls(final @NotNull DispatchMode mode, final @NotNull Way way,
                                                   final @NotNull Behind behind, final int count) throws Exception {
        for (int trial = 0; trial < TRIALS; trial++) {
            final Outcome outcome = trial(mode, way, behind, count);
            assertThat(outcome.delivered() && outcome.handedOver() && outcome.open())
                    .as("a packet behind the switch packet reached a listener and the connection went on into TLS")
                    .isFalse();
            if (way.covered()) {
                assertThat(outcome.delivered())
                        .as("a covered handover lets nothing behind the switch packet reach a listener")
                        .isFalse();
            }
        }
    }

    /**
     * How the listener of the switch packet hands over.
     */
    enum Way {
        INLINE(true),
        EXECUTE(true),
        SUBMIT(true),
        LAZY_EXECUTE(true),
        AFTER_ITERATION(false),
        FUTURE_LISTENER_ON_THE_LOOP(true),
        SCHEDULE_ZERO(false),
        SCHEDULE_ONE_MILLISECOND(false),
        FUTURE_COMPLETED_ELSEWHERE(false),
        OTHER_THREAD(false),
        VIRTUAL_THREAD(false),
        EXECUTOR_GROUP(false),
        COMPLETABLE_FUTURE(false);

        private final boolean covered;

        Way(final boolean covered) {
            this.covered = covered;
        }

        boolean covered() {
            return this.covered;
        }
    }

    /**
     * What the listener of a packet behind the switch packet does.
     */
    enum Behind {
        NOTHING,
        QUEUES,
        SLOW
    }

    private record Outcome(boolean delivered, boolean open, boolean handedOver) {
    }

    private @NotNull Outcome trial(final @NotNull DispatchMode mode, final @NotNull Way way,
                                   final @NotNull Behind behind, final int count) throws Exception {
        final List<String> plaintext = new CopyOnWriteArrayList<>();
        final CompletableFuture<Channel> connexEnd = new CompletableFuture<>();
        final CompletableFuture<Boolean> handedOver = new CompletableFuture<>();
        final ConnexChannel connex = CONNEX.get(mode);
        final Channel listening = new ServerBootstrap().group(this.loops).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final SocketChannel channel) {
                        connex.install(channel, (phase, connection) -> LOGIN.equals(phase)
                                ? new Switcher(channel, connection, way, behind, plaintext, handedOver)
                                : (HelloListener) packet -> { });
                        connexEnd.complete(channel);
                    }
                }).bind(new InetSocketAddress("127.0.0.1", 0)).sync().channel();
        final Channel peer = new Bootstrap().group(this.loops).channel(NioSocketChannel.class)
                .handler(new Discarding()).connect(listening.localAddress()).sync().channel();
        try {
            final Channel channel = connexEnd.get(WAIT_SECONDS, TimeUnit.SECONDS);
            final byte[][] frames = new byte[count + 1][];
            frames[0] = framed("switch");
            for (int i = 1; i <= count; i++) {
                frames[i] = framed("behind" + i);
            }
            peer.writeAndFlush(Unpooled.wrappedBuffer(frames)).sync();
            final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
            while (!handedOver.isDone() && channel.isOpen() && System.nanoTime() < deadline) {
                Thread.sleep(1);
            }
            Thread.sleep(SETTLE_MILLIS);
            final boolean open = channel.isOpen();
            channel.close().sync();
            return new Outcome(!plaintext.isEmpty(), open, handedOver.getNow(false));
        } finally {
            peer.close().sync();
            listening.close().sync();
        }
    }

    private static final class Switcher implements HelloListener {

        private final Channel channel;

        private final Connection connection;

        private final Way way;

        private final Behind behind;

        private final List<String> plaintext;

        private final CompletableFuture<Boolean> handedOver;

        Switcher(final @NotNull Channel channel, final @NotNull Connection connection, final @NotNull Way way,
                 final @NotNull Behind behind, final @NotNull List<String> plaintext,
                 final @NotNull CompletableFuture<Boolean> handedOver) {
            this.channel = channel;
            this.connection = connection;
            this.way = way;
            this.behind = behind;
            this.plaintext = plaintext;
            this.handedOver = handedOver;
        }

        @Override
        public void onHello(final Hello packet) {
            if (!"switch".equals(packet.name())) {
                this.plaintext.add(packet.name());
                switch (this.behind) {
                    case QUEUES -> this.channel.eventLoop().execute(() -> { });
                    case SLOW -> pause(SLOW_MILLIS);
                    default -> { }
                }
                return;
            }
            final Runnable handover = () -> {
                try {
                    CryptoInstaller.handOverBeforeEntering(this.channel, this.connection, PLAY,
                            h -> PLAY.equals(h.entering()) ? acceptorTls.handoverAt(new CryptoHandover(null,
                                    h.entering(), h.remoteAddress(), CryptoHandover.Role.ACCEPTOR)) : null,
                            CryptoHandover.Role.ACCEPTOR);
                    this.connection.enterPhase(PLAY);
                    this.handedOver.complete(true);
                } catch (final RuntimeException refused) {
                    this.handedOver.complete(false);
                }
            };
            final EventLoop loop = this.channel.eventLoop();
            switch (this.way) {
                case INLINE -> {
                    if (loop.inEventLoop()) {
                        handover.run();
                    } else {
                        loop.execute(handover);
                    }
                }
                case EXECUTE -> loop.execute(handover);
                case SUBMIT -> loop.submit(handover);
                case LAZY_EXECUTE -> ((SingleThreadEventExecutor) loop).lazyExecute(handover);
                case AFTER_ITERATION -> ((SingleThreadEventLoop) loop).executeAfterEventLoopIteration(handover);
                case FUTURE_LISTENER_ON_THE_LOOP -> loop.newSucceededFuture(null).addListener(f -> handover.run());
                case SCHEDULE_ZERO -> loop.schedule(handover, 0, TimeUnit.NANOSECONDS);
                case SCHEDULE_ONE_MILLISECOND -> loop.schedule(handover, 1, TimeUnit.MILLISECONDS);
                case FUTURE_COMPLETED_ELSEWHERE -> {
                    final Promise<Void> promise = loop.newPromise();
                    promise.addListener(f -> handover.run());
                    elsewhere.next().execute(() -> promise.setSuccess(null));
                }
                case OTHER_THREAD -> new Thread(() -> {
                    pause(OTHER_THREAD_MILLIS);
                    loop.execute(handover);
                }).start();
                case VIRTUAL_THREAD -> Thread.ofVirtual().start(() -> loop.execute(handover));
                case EXECUTOR_GROUP -> elsewhere.next().execute(() -> loop.execute(handover));
                case COMPLETABLE_FUTURE -> CompletableFuture.runAsync(() -> { }).thenRun(() -> loop.execute(handover));
                default -> throw new IllegalStateException();
            }
        }
    }

    private static void pause(final long millis) {
        try {
            Thread.sleep(millis);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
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
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0, Hello.class, HelloListener.class, new HelloCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, 0, Hello.class, HelloListener.class, new HelloCodec())
                .build();
    }

    private static byte[] framed(final @NotNull String name) {
        final ByteBuf body = Unpooled.buffer();
        final ByteBuf frame = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(body).writeVarInt(0);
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
