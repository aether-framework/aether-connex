package de.splatgames.aether.connex.benchmarks.dispatch;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.embedded.EmbeddedChannel;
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
 * What a plaintext phase that leads into an encrypted phase costs per packet, against one that does
 * not, measured and printed but never gated on.
 *
 * <p>A phase that is itself {@code PLAINTEXT} and has a declared transition into an
 * {@code ENCRYPTED} phase holds further frames back while a packet it handed to a listener may have
 * queued a handover on the event loop, and stops reading meanwhile. The {@code phase} parameter
 * builds the same protocol twice: {@code plain}, whose next phase is declared {@code PLAINTEXT}, and
 * {@code pausing}, whose next phase is declared {@code ENCRYPTED}. Everything else is identical, so
 * the difference between the two is the cost of that rule.
 *
 * <h2>What is measured</h2>
 *
 * <ul>
 *   <li>{@link #embeddedOneFramePerRead()} and {@link #embeddedSixteenFramesPerRead()}: one read of
 *       one or sixteen frames on an {@code EmbeddedChannel}, then its pending tasks. An
 *       {@code EmbeddedChannel}'s event loop does not report its waiting tasks, so a pausing phase
 *       there pauses after every packet: these two are the upper bound of the rule's cost.</li>
 *   <li>{@link #socketBurstOf1000Frames()}: a thousand frames written in one go over loopback, until
 *       the listener on the accepting side has handled all of them. This is the figure for a real
 *       event loop, where a listener that queued nothing costs no pause.</li>
 * </ul>
 *
 * <p>Wall clock is the only figure here, which is why nothing reads it back: on a shared machine it
 * moves with the load, and this class therefore lives beside the other drivers rather than among
 * the gated benchmarks. Compare runs of two versions alternately, on the same machine, and read the
 * ratio of {@code pausing} to {@code plain} rather than an absolute number.
 *
 * <h2>Running it</h2>
 *
 * <pre>{@code
 * mvn -pl aether-connex-benchmarks -am -DskipTests compile
 * mvn -pl aether-connex-benchmarks dependency:build-classpath -Dmdep.outputFile=cp.txt
 * java -cp aether-connex-benchmarks/target/classes:$(cat aether-connex-benchmarks/cp.txt) \
 *      de.splatgames.aether.connex.benchmarks.dispatch.PausingPhaseBenchmark
 * }</pre>
 *
 * @author Erik Pförtner
 * @since 0.1.2
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 3, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(value = 1, jvmArgsAppend = {"-Dio.netty.leakDetection.level=disabled"})
public class PausingPhaseBenchmark {

    private static final PhaseId CLEAR = PhaseId.of("clear");

    private static final PhaseId NEXT = PhaseId.of("next");

    private static final int PING_ID = 0x05;

    private static final int PAYLOAD_VALUE = 0x2A;

    private static final int MAX_FRAME_LENGTH = 2048;

    private static final int FRAMES_PER_READ = 16;

    private static final int BURST = 1000;

    private static final String LOOPBACK = "127.0.0.1";

    /**
     * Whether the phase after the measured one is declared {@code PLAINTEXT} ({@code plain}) or
     * {@code ENCRYPTED} ({@code pausing}). Set by JMH.
     */
    @Param({"plain", "pausing"})
    public String phase;

    private final AtomicLong embeddedCount = new AtomicLong();

    private final AtomicLong socketCount = new AtomicLong();

    private byte[] frame;

    private byte[] sixteen;

    private byte[] burst;

    private EmbeddedChannel channel;

    private ChannelPipeline pipeline;

    private EventLoopGroup group;

    private Channel server;

    private Channel client;

    /**
     * Creates the state JMH measures against.
     */
    public PausingPhaseBenchmark() {
    }

    /**
     * Runs every benchmark of this class and prints the figures.
     *
     * @param args ignored
     * @throws RunnerException if JMH fails to run a benchmark
     */
    public static void main(final String @NotNull [] args) throws RunnerException {
        new Runner(new OptionsBuilder()
                .include(PausingPhaseBenchmark.class.getName() + "\\.")
                .shouldFailOnError(true)
                .build())
                .run();
    }

    /**
     * Installs the protocol on an {@code EmbeddedChannel} and on the accepting end of a loopback
     * connection, and encodes the frames the benchmarks write.
     *
     * @throws InterruptedException if interrupted while binding or connecting
     */
    @Setup(Level.Trial)
    public void installTheProtocolOnBothChannels() throws InterruptedException {
        final Protocol protocol = protocol("pausing".equals(this.phase));
        this.frame = frame();
        this.sixteen = repeat(this.frame, FRAMES_PER_READ);
        this.burst = repeat(this.frame, BURST);
        this.channel = new EmbeddedChannel();
        ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(this.channel, (p, c) -> (PingListener) ping -> this.embeddedCount.incrementAndGet());
        this.pipeline = this.channel.pipeline();

        this.group = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR,
                MAX_FRAME_LENGTH);
        final AtomicLong counted = this.socketCount;
        this.server = new ServerBootstrap().group(this.group).channel(NioServerSocketChannel.class)
                .childHandler(new ChannelInitializer<SocketChannel>() {
                    @Override
                    protected void initChannel(final @NotNull SocketChannel accepted) {
                        connex.install(accepted, (p, c) -> (PingListener) ping -> counted.incrementAndGet());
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
            this.channel.checkException();
            this.channel.finishAndReleaseAll();
        } finally {
            this.client.close().sync();
            this.server.close().sync();
            this.group.shutdownGracefully(0, 1, TimeUnit.SECONDS).sync();
        }
        if (this.embeddedCount.get() == 0L && this.socketCount.get() == 0L) {
            throw new IllegalStateException("Not one frame reached a listener, so this trial measured a "
                    + "pipeline that delivered nothing.");
        }
    }

    /**
     * One read carrying one frame on an {@code EmbeddedChannel}, then its pending tasks.
     *
     * @return the number of packets delivered so far, so the work is not eliminated
     */
    @Benchmark
    public long embeddedOneFramePerRead() {
        this.pipeline.fireChannelRead(Unpooled.wrappedBuffer(this.frame));
        this.channel.runPendingTasks();
        return this.embeddedCount.get();
    }

    /**
     * One read carrying sixteen frames on an {@code EmbeddedChannel}, then its pending tasks.
     *
     * @return the number of packets delivered so far, so the work is not eliminated
     */
    @Benchmark
    public long embeddedSixteenFramesPerRead() {
        this.pipeline.fireChannelRead(Unpooled.wrappedBuffer(this.sixteen));
        this.channel.runPendingTasks();
        return this.embeddedCount.get();
    }

    /**
     * A thousand frames written in one go over loopback, until the accepting side handled them all.
     *
     * @return the number of packets delivered so far
     */
    @Benchmark
    @OutputTimeUnit(TimeUnit.MICROSECONDS)
    public long socketBurstOf1000Frames() {
        final long target = this.socketCount.get() + BURST;
        this.client.writeAndFlush(Unpooled.wrappedBuffer(this.burst));
        while (this.socketCount.get() < target) {
            Thread.onSpinWait();
        }
        return target;
    }

    private static @NotNull Protocol protocol(final boolean pausing) {
        return new PacketRegistry()
                .declarePhase(CLEAR)
                .declarePhase(NEXT, PhaseAttributes.defaults()
                        .withSecurityLevel(pausing ? SecurityLevel.ENCRYPTED : SecurityLevel.PLAINTEXT))
                .declareInitialPhase(CLEAR)
                .declareTransition(CLEAR, NEXT)
                .register(CLEAR, PacketDirection.TO_ACCEPTOR, PING_ID, Ping.class, PingListener.class,
                        new PingCodec())
                .build();
    }

    private static byte @NotNull [] frame() {
        final ByteBuf payload = Unpooled.buffer();
        final ByteBuf framed = Unpooled.buffer();
        try {
            final PacketBuffer body = PacketBuffer.wrapping(payload);
            body.writeVarInt(PING_ID);
            body.writeVarInt(PAYLOAD_VALUE);
            PacketBuffer.wrapping(framed).writeVarInt(payload.readableBytes());
            framed.writeBytes(payload);
            final byte[] bytes = new byte[framed.readableBytes()];
            framed.readBytes(bytes);
            return bytes;
        } finally {
            payload.release();
            framed.release();
        }
    }

    private static byte @NotNull [] repeat(final byte @NotNull [] one, final int times) {
        final byte[] all = new byte[one.length * times];
        for (int i = 0; i < times; i++) {
            System.arraycopy(one, 0, all, i * one.length, one.length);
        }
        return all;
    }

    interface PingListener extends PacketListener {

        void onPing(@NotNull Ping packet);
    }

    record Ping(int value) implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(this);
        }
    }

    record PingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            return new Ping(buffer.readVarInt());
        }
    }
}
