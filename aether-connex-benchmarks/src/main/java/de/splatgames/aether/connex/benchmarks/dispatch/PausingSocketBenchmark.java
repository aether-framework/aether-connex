package de.splatgames.aether.connex.benchmarks.dispatch;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.benchmarks.dispatch.PausingPhaseBenchmark.PingListener;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import io.netty.channel.socket.SocketChannel;
import io.netty.channel.socket.nio.NioServerSocketChannel;
import io.netty.channel.socket.nio.NioSocketChannel;
import org.jetbrains.annotations.NotNull;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.net.InetSocketAddress;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * What a plaintext phase that leads into an encrypted phase costs on a real socket, by dispatch mode
 * and by whether its listener queues a task on the event loop, measured and printed but never gated
 * on.
 *
 * <p>A thousand frames are written in one go over loopback, and the measurement ends when the
 * listener on the accepting side has handled all of them. The parameters:
 *
 * <ul>
 *   <li>{@code phase}: {@code plain}, whose next phase is declared {@code PLAINTEXT}, or
 *       {@code pausing}, whose next phase is declared {@code ENCRYPTED}. Only a pausing phase holds
 *       frames back.</li>
 *   <li>{@code mode}: the dispatch mode of the measured phase.</li>
 *   <li>{@code listener}: {@code quiet}, a listener that only counts, or {@code queues}, one that
 *       also queues an empty task on the channel's event loop for every packet. On the event loop a
 *       pausing phase pauses only behind a listener that queued something, so {@code quiet} measures
 *       the check alone and {@code queues} a pause after every packet. An offloaded pausing phase
 *       pauses after every packet either way.</li>
 * </ul>
 *
 * <p>Wall clock is the only figure here: on a shared machine it moves with the load. Compare runs
 * of two versions alternately on the same machine, and read the ratio of {@code pausing} to
 * {@code plain} within one run rather than an absolute number. Run it like
 * {@link PausingPhaseBenchmark}, naming this class.
 *
 * @author Erik Pförtner
 * @since 0.1.2
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1, jvmArgsAppend = {"-Dio.netty.leakDetection.level=disabled"})
public class PausingSocketBenchmark {

    private static final int MAX_FRAME_LENGTH = 2048;

    private static final int BURST = 1000;

    private static final String LOOPBACK = "127.0.0.1";

    private static final long SHUTDOWN_SECONDS = 5L;

    /**
     * Whether the phase after the measured one is declared {@code PLAINTEXT} ({@code plain}) or
     * {@code ENCRYPTED} ({@code pausing}). Set by JMH.
     */
    @Param({"plain", "pausing"})
    public String phase;

    /**
     * The dispatch mode of the measured phase, a {@link DispatchMode} constant. Set by JMH.
     */
    @Param({"EVENT_LOOP", "ORDERED_OFFLOAD"})
    public String mode;

    /**
     * Whether the listener only counts ({@code quiet}) or also queues an empty task on the event
     * loop for every packet ({@code queues}). Set by JMH.
     */
    @Param({"quiet", "queues"})
    public String listener;

    private final AtomicLong count = new AtomicLong();

    private byte[] burst;

    private EventLoopGroup group;

    private ConnexChannel connex;

    private Channel server;

    private Channel client;

    /**
     * Creates the state JMH measures against.
     */
    public PausingSocketBenchmark() {
    }

    /**
     * Runs every benchmark of this class and prints the figures.
     *
     * @param args ignored
     * @throws RunnerException if JMH fails to run a benchmark
     */
    public static void main(final String @NotNull [] args) throws RunnerException {
        new Runner(new OptionsBuilder()
                .include(PausingSocketBenchmark.class.getName() + "\\.")
                .shouldFailOnError(true)
                .build())
                .run();
    }

    /**
     * Installs the protocol on the accepting end of a loopback connection and encodes the burst.
     *
     * @throws InterruptedException if interrupted while binding or connecting
     */
    @Setup(Level.Trial)
    public void connect() throws InterruptedException {
        final Protocol protocol = PausingPhaseBenchmark.protocol("pausing".equals(this.phase),
                DispatchMode.valueOf(this.mode));
        final boolean queues = "queues".equals(this.listener);
        this.burst = PausingPhaseBenchmark.repeat(PausingPhaseBenchmark.frame(), BURST);
        this.group = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        final ConnexChannel installer = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR,
                MAX_FRAME_LENGTH);
        this.connex = installer;
        final AtomicLong counted = this.count;
        final Runnable nothing = () -> { };
        this.server = new ServerBootstrap().group(this.group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final @NotNull SocketChannel accepted) {
                        installer.install(accepted, (p, c) -> (PingListener) ping -> {
                            if (queues) {
                                accepted.eventLoop().execute(nothing);
                            }
                            counted.incrementAndGet();
                        });
                    }
                }).bind(new InetSocketAddress(LOOPBACK, 0)).sync().channel();
        this.client = new Bootstrap().group(this.group).channel(NioSocketChannel.class)
                .handler(new ChannelInboundHandlerAdapter())
                .connect(this.server.localAddress()).sync().channel();
    }

    /**
     * Closes both channels and refuses a trial in which no frame reached a listener.
     *
     * @throws InterruptedException if interrupted while closing
     */
    @TearDown(Level.Trial)
    public void closeAndRefuseATrialThatDeliveredNothing() throws InterruptedException {
        try {
            this.client.close().sync();
            this.server.close().sync();
            this.connex.shutdownOffloadedDelivery().await(SHUTDOWN_SECONDS, TimeUnit.SECONDS);
        } finally {
            this.group.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
        if (this.count.get() == 0L) {
            throw new IllegalStateException("Not one frame reached a listener, so this trial measured a "
                    + "pipeline that delivered nothing.");
        }
    }

    /**
     * A thousand frames written in one go over loopback, until the accepting side handled them all.
     *
     * @return the number of packets delivered so far
     */
    @Benchmark
    public long socketBurstOf1000Frames() {
        final long target = this.count.get() + BURST;
        this.client.writeAndFlush(Unpooled.wrappedBuffer(this.burst));
        while (this.count.get() < target) {
            Thread.onSpinWait();
        }
        return target;
    }
}
