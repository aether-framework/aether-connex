package de.splatgames.aether.connex.benchmarks;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.TearDown;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.profile.GCProfiler;
import org.openjdk.jmh.results.Result;
import org.openjdk.jmh.results.RunResult;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.RunnerException;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.util.Collection;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

/**
 * What one frame costs on its way from the socket to a listener, measured under warmup and gated on.
 *
 * <p>Allocation per operation is the figure this module gates on, and wall clock is the figure it
 * only ever prints. Nothing in {@link #main(String[])} reads a time, a rate or a percentile: a two
 * percent timing gate on a shared machine fires on scheduling noise, while a move in
 * {@code gc.alloc.rate.norm} is an object that was added to the path.
 *
 * <h2>Running it</h2>
 *
 * <p>Nothing here runs during {@code mvn verify}: this module is compiled on every build and
 * measured on demand. The gate is entered through {@code main} and it fails by throwing rather than
 * by printing:
 *
 * <pre>{@code
 * mvn -pl aether-connex-benchmarks -am -DskipTests compile
 * mvn -pl aether-connex-benchmarks dependency:build-classpath -Dmdep.outputFile=cp.txt
 * java -cp aether-connex-benchmarks/target/classes:$(cat aether-connex-benchmarks/cp.txt) \
 *      de.splatgames.aether.connex.benchmarks.DispatchBenchmark
 * }</pre>
 *
 * <p>All three lines run from the repository root. {@code -Dmdep.outputFile} is resolved against
 * the selected module's own base directory regardless of where {@code mvn} was invoked from, so
 * {@code cp.txt} lands in {@code aether-connex-benchmarks/}, not in the directory the command was
 * typed in - the {@code cat} above names that path rather than the bare file name for that reason.
 *
 * <p>The {@code compile} step matters more than it looks: JMH is an annotation processor, and a
 * module compiled without one running produces no {@code META-INF/BenchmarkList} at all. That much
 * this version of JMH refuses out loud. What it does not refuse is a list that names fewer
 * benchmarks than this class declares - a method that lost its annotation, or a stale {@code target}
 * directory whose list predates a rename - because a run that measured two of three still finishes
 * and still reports success. Counting them is therefore part of the gate rather than an assumption
 * underneath it.
 *
 * <h2>What is measured, and what it is an upper bound on</h2>
 *
 * <p>One frame handed to a pipeline that
 * {@link de.splatgames.aether.connex.ConnexChannel#install(io.netty.channel.Channel,
 * de.splatgames.aether.connex.api.connection.ListenerFactory)} built, on an
 * {@code EmbeddedChannel}, arriving whole and decoding into one packet that reaches one listener.
 *
 * <p>That is deliberately more than a dispatch. The dispatcher itself is an internal type of
 * {@code aether-connex-core} and this module may not import an internal package - the rule that
 * keeps internals internal has no exemption for a benchmark - so what is reachable from here is the
 * whole installed pipeline: the buffer this benchmark wraps around the frame's bytes, the framing
 * layer that cuts the length prefix off it, the dispatch that decodes the payload, and the listener
 * call. Every one of those allocates something, so the figure is a strict upper bound on what a
 * dispatch costs on its own, and the inequality runs one way only. A ceiling that holds for this
 * figure holds for the dispatch inside it, which is what makes the bound below worth enforcing. A
 * figure that rises says an object was added somewhere on the path and does not say where: the
 * framing layer and the wrapper this benchmark makes are inside the same number.
 *
 * <p>The narrower figure - the dispatch alone, counted per thread rather than per JVM - is taken in
 * {@code aether-connex-core}'s own test sources, from inside the package that owns the dispatcher.
 * The two numbers answer different questions and are not comparable: this one includes the framing
 * layer and the harness's wrapper, and it is divided out of a whole-JVM allocation counter rather
 * than one thread's.
 *
 * {@snippet lang=java :
 * // The protocol this benchmark installs, and the shape any caller would write.
 * Protocol protocol = new PacketRegistry()
 *         .declarePhase(PhaseId.of("play"))
 *         .declareInitialPhase(PhaseId.of("play"))
 *         .register(PhaseId.of("play"), PacketDirection.TO_ACCEPTOR, 0x05,
 *                 Ping.class, PingListener.class, new PingCodec())
 *         .build();
 * ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, 2048);
 * }
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
// The fork is told the leak detection level rather than left to inherit one. This path runs buffers
// through the channel's own allocator, which is exactly what the detector wraps, and at PARANOID its
// trace records cost about 2208 bytes a read - an order of magnitude above the budget below, and a
// figure about the detector rather than about a dispatch.
@Fork(value = 1, jvmArgsAppend = {"-Dio.netty.leakDetection.level=disabled"})
public class DispatchBenchmark {

    /**
     * The largest frame the installed connection accepts, in bytes.
     *
     * <p>A frame limit is a required argument of every spelling of this framing layer, so this is
     * stated rather than defaulted.
     */
    public static final int MAX_FRAME_LENGTH = 2048;

    // Where the listener leaves the packet it was handed: a static field the compiler cannot follow,
    // so that the one object this measurement insists on seeing cannot be scalar-replaced away.
    static @Nullable Ping delivered;

    private static final Logger LOG = Logger.getLogger(DispatchBenchmark.class.getName());

    private static final String ALLOCATION_PER_OPERATION = "gc.alloc.rate.norm";

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int PACKET_ID = 0x05;

    private static final int PAYLOAD_VALUE = 0x2A;

    /**
     * The budget the whole path's allocation per operation has to land inside.
     *
     * <p>Read on the reference machine this package's documentation names, one fork, five warmup
     * and five measurement iterations of one second, with no JVM flags beyond the leak detector line
     * above: 120 bytes an operation for the whole path, from the buffer wrapped around the frame's
     * bytes through to the listener call. The ceiling sits eight bytes over that reading - less than
     * one object header on every layout this class has run under - rather than leaving whole objects
     * of headroom: {@code gc.alloc.rate.norm} is object-layout arithmetic over an operation count,
     * not a wall-clock figure, and it read bit-identical across three JVM launches and fifteen
     * iterations in the run this budget was taken from. What moves this metric is a change to the
     * code under measurement or a flag such as {@code -XX:-UseCompressedOops} that changes the object
     * layout itself, and a run under such a flag is a different measurement that is meant to fail
     * here rather than be pre-absorbed into a wide band.
     *
     * <p>Two-sided on purpose. The ceiling is what notices an object added to the path. The floor is
     * what an emptied path fails: a pipeline that decoded nothing would allocate nothing and would
     * sail under a ceiling on its own, which is the whole failure mode a one-sided allocation gate
     * has. The delivery count checked at the end of the trial is the second half of that guard, and
     * the stricter half - it fails a run in which not one frame became a packet, whatever the
     * allocation figure said.
     */
    private static final Map<String, Budget> BUDGETS = Map.of(
            "deliverOneFrame", new Budget(48.0d, 128.0d, 120.00d));

    private byte[] frame;

    private EmbeddedChannel channel;

    private ChannelPipeline pipeline;

    private CountingListener listener;

    /**
     * Creates the state one trial is measured against.
     *
     * <p>JMH constructs this itself, once per trial, through the subclass its processor generates,
     * which is why it is public and why the class is not final. Nothing is built here: the
     * connection and the frame it reads are set up in
     * {@link #installAConnectionAndEncodeTheFrameItReads()}, which JMH calls after construction and
     * before the first measured operation.
     */
    public DispatchBenchmark() {
    }

    /**
     * Runs every benchmark this class declares and fails if any of them left its recorded budget.
     *
     * <p>Exits normally when every figure landed inside its budget, and throws otherwise. Three
     * things are checked and none of them is a duration: that JMH found and ran every benchmark this
     * class declares, that allocation per operation is at or above its floor, and that it is at or
     * below its ceiling. A fourth is checked inside the forked JVM, where this method cannot see it:
     * the trial ends by refusing a run in which no frame ever reached the listener.
     *
     * @param args ignored; the run is configured here rather than from the command line, because a
     *             gate whose thresholds can be argued away on the command line is not a gate
     * @throws RunnerException       if JMH itself could not complete the run, which includes a trial
     *                               that ended with no frame having been delivered
     * @throws IllegalStateException if a benchmark this class declares did not run, or if one of
     *                               them allocated outside its recorded budget
     */
    public static void main(final String @NotNull [] args) throws RunnerException {
        final Collection<RunResult> results = new Runner(new OptionsBuilder()
                .include(DispatchBenchmark.class.getName() + "\\.")
                .addProfiler(GCProfiler.class)
                .shouldFailOnError(true)
                .build())
                .run();

        everyBenchmarkThisClassDeclaresActuallyRan(results);
        allocationPerOperationIsWithinItsRecordedBudget(results);
    }

    /**
     * Builds the protocol, installs it on an {@code EmbeddedChannel} and encodes the frame every
     * operation delivers.
     *
     * <p>An {@code EmbeddedChannel} is registered, answers for its own event loop from any thread
     * and has a peer address, which is the whole of what an install demands, so no event loop and no
     * socket are involved in the figure.
     */
    @Setup(Level.Trial)
    public void installAConnectionAndEncodeTheFrameItReads() {
        final Protocol protocol = new PacketRegistry()
                .declarePhase(PLAY)
                .declareInitialPhase(PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, PACKET_ID,
                        Ping.class, PingListener.class, new PingCodec())
                .build();

        this.listener = new CountingListener();
        this.channel = new EmbeddedChannel();
        ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(this.channel, (phase, connection) -> this.listener);
        this.pipeline = this.channel.pipeline();
        this.frame = encodeOneFrame();
    }

    /**
     * Fails the trial if the pipeline never turned a frame into a packet, then releases the channel.
     *
     * @throws IllegalStateException if not one frame reached the listener, which is what an
     *                               allocation figure alone cannot tell from a path that got
     *                               cheaper
     */
    @TearDown(Level.Trial)
    public void refuseATrialInWhichNoFrameBecameAPacket() {
        try {
            this.channel.checkException();
            if (this.listener.received == 0L) {
                throw new IllegalStateException("Not one frame reached the listener, so this trial "
                        + "measured a pipeline that delivered nothing. An allocation ceiling cannot "
                        + "tell that from a path that got cheaper, which is why this is checked "
                        + "rather than inferred.");
            }
        } finally {
            this.channel.finishAndReleaseAll();
        }
    }

    /**
     * Hands one whole frame to the installed pipeline and returns how many packets have been
     * delivered so far.
     *
     * <p>The buffer is wrapped around a shared array rather than copied, so the wrapper is the only
     * thing this method adds to the figure the pipeline itself produces. The pipeline takes
     * ownership of it and releases it, the way it releases what a socket hands it.
     *
     * @return the running delivery count, returned so that the work cannot be eliminated as dead
     */
    @Benchmark
    public long deliverOneFrame() {
        this.pipeline.fireChannelRead(Unpooled.wrappedBuffer(this.frame));
        return this.listener.received;
    }

    private byte @NotNull [] encodeOneFrame() {
        final ByteBuf payload = Unpooled.buffer(16);
        final ByteBuf framed = Unpooled.buffer(24);
        try {
            final PacketBuffer written = PacketBuffer.wrapping(payload);
            written.writeVarInt(PACKET_ID);
            written.writeVarInt(PAYLOAD_VALUE);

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

    private static void everyBenchmarkThisClassDeclaresActuallyRan(
            final @NotNull Collection<RunResult> results) {
        if (results.size() != BUDGETS.size()) {
            throw new IllegalStateException("JMH measured " + results.size() + " of the "
                    + BUDGETS.size() + " benchmarks this class declares. A run that measured only "
                    + "some of them still finishes and still reports success, which leaves the "
                    + "missing one ungated; the usual causes are a method that lost its @Benchmark "
                    + "annotation and a stale target directory whose META-INF/BenchmarkList "
                    + "predates a rename. A module compiled without the compiler plugin's proc "
                    + "parameter produces no list at all and is refused before this check runs, "
                    + "which is why this module's own pom sets that parameter.");
        }
    }

    private static void allocationPerOperationIsWithinItsRecordedBudget(
            final @NotNull Collection<RunResult> results) {
        for (final RunResult result : results) {
            final String benchmark = result.getParams().getBenchmark();
            final String name = benchmark.substring(benchmark.lastIndexOf('.') + 1);
            final Budget budget = BUDGETS.get(name);
            if (budget == null) {
                throw new IllegalStateException("The run measured " + benchmark + ", which has no "
                        + "recorded budget. Every benchmark this class declares is gated; a new one "
                        + "adds its own budget beside the others rather than running ungated.");
            }
            final double perOperation = allocationPerOperation(result);
            LOG.info(() -> String.format(Locale.ROOT, "%s: %.4f bytes an operation, recorded %.2f, "
                            + "budget %.1f to %.1f",
                    name, perOperation, budget.recorded(), budget.floor(), budget.ceiling()));
            if (Double.isNaN(perOperation)) {
                throw new IllegalStateException(name + " read NaN bytes an operation. GCProfiler "
                        + "divides allocated bytes by the iteration's operation count, and produces "
                        + "NaN when that count is zero for one iteration and the run's average then "
                        + "carries it; NaN fails both comparisons below silently, so it is rejected "
                        + "here rather than trusted to be caught by a floor or a ceiling.");
            }
            if (perOperation < budget.floor()) {
                throw new IllegalStateException(name + " allocated " + perOperation + " bytes an "
                        + "operation, below its floor of " + budget.floor() + ". A path that "
                        + "delivered nothing allocates nothing, so this is the bound that empties "
                        + "out when the body of the dispatch does.");
            }
            if (perOperation > budget.ceiling()) {
                throw new IllegalStateException(name + " allocated " + perOperation + " bytes an "
                        + "operation, above its ceiling of " + budget.ceiling() + ". The recorded "
                        + "reading is " + budget.recorded() + ", so this is another object per "
                        + "frame rather than measurement noise.");
            }
        }
    }

    // GCProfiler adds gc.alloc.rate.norm only when the allocation it measured was non-zero, so the
    // key is missing on exactly the outcome a gate on allocation most wants to see. Absent is zero,
    // and reading it by key without saying so is a NullPointerException on the best possible run.
    private static double allocationPerOperation(final @NotNull RunResult result) {
        final @Nullable Result<?> allocated =
                result.getSecondaryResults().get(ALLOCATION_PER_OPERATION);
        return allocated == null ? 0.0d : allocated.getScore();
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

    static final class CountingListener implements PingListener {

        private long received;

        @Override
        public void onPing(final @NotNull Ping packet) {
            delivered = packet;
            this.received++;
        }
    }

    // floor and ceiling are what the gate enforces; recorded is what the machine named in BUDGETS
    // actually read, kept beside them so that a failure can say how far the run moved rather than
    // only that it left the range.
    private record Budget(double floor, double ceiling, double recorded) {
    }
}
