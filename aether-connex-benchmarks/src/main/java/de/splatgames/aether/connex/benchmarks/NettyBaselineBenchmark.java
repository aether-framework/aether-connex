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
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.ByteToMessageDecoder;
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

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import java.util.logging.Logger;

/**
 * What one frame costs through this framework and what the same frame costs through a pipeline
 * somebody wrote on Netty themselves, measured in one JVM and published as a ratio.
 *
 * <p>This is the most persuasive figure this project can publish and the one most easily made
 * flattering by accident, because every check the bare-Netty side forgets is overhead this framework
 * appears to charge for nothing. So the two sides are the same protocol down to the spelling of the
 * length prefix, and what each one does to earn that claim is written out under
 * <em>Is the comparison fair</em> below, item by item, including where it is not certain.
 *
 * <p>Allocation per operation is the figure, and both sides are {@code @Benchmark} methods in this
 * one class so that one JVM, one JIT regime and one profiler pass cover them. A ratio of two
 * {@code gc.alloc.rate.norm} readings taken that way is worth citing: the metric is object-layout
 * arithmetic over an operation count and reads bit-identical across launches, where a ratio of two
 * stopwatch readings on a shared machine is a ratio of two pieces of weather. There is no wall-clock
 * arm here and nothing in {@link #main(String[])} reads a time, a rate or a percentile.
 *
 * <h2>Running it</h2>
 *
 * <p>Nothing here runs during {@code mvn verify}: this module is compiled on every build and
 * measured on demand. The gate is entered through {@code main} and it fails by throwing rather than
 * by printing:
 *
 * <pre>{@code
 * mvn -B -ntp -pl aether-connex-benchmarks -am -DskipTests compile
 * mvn -B -ntp -pl aether-connex-benchmarks dependency:build-classpath -Dmdep.outputFile=target/cp.txt
 * java -cp aether-connex-benchmarks/target/classes:$(cat aether-connex-benchmarks/target/cp.txt) \
 *      de.splatgames.aether.connex.benchmarks.NettyBaselineBenchmark
 * }</pre>
 *
 * <p>All three lines run from the repository root as they stand, and the classpath file lands under
 * {@code target} so that a measurement run leaves nothing behind for someone to commit by accident.
 * The {@code compile} step matters more than it looks: JMH is an annotation processor, and a module
 * compiled without one running produces no {@code META-INF/BenchmarkList} at all. What JMH does not
 * refuse is a list naming fewer benchmarks than this class declares, and here that failure is worse
 * than usual - a run that measured one of the two sides still finishes, still reports success, and
 * has no second figure to divide by. Counting them is part of the gate rather than an assumption
 * underneath it.
 *
 * <h2>What is measured</h2>
 *
 * <p>One whole frame handed to a pipeline on an {@code EmbeddedChannel}, decoding into one packet
 * that reaches one listener, on both sides. The frame carries a packet id, a number and a
 * length-prefixed byte array, which is the smallest shape that has a bounded allocation in it - a
 * packet of fixed-width fields alone would never reach the check that this framework exists for.
 *
 * <p>The Aether Connex side is
 * {@link de.splatgames.aether.connex.ConnexChannel#install(io.netty.channel.Channel,
 * de.splatgames.aether.connex.api.connection.ListenerFactory)} over a registered protocol, which is
 * the framing layer, the dispatch and the listener call. The bare-Netty side is a
 * {@link io.netty.handler.codec.ByteToMessageDecoder} and a
 * {@link io.netty.channel.ChannelInboundHandlerAdapter} written in this file against Netty alone,
 * reaching none of this framework's classes to do its work. Both are handed the same bytes, wrapped
 * the same way, by benchmark methods that differ only in which pipeline they fire at.
 *
 * <p>The two figures, their difference and their ratio are recorded beside the comparison each one
 * justifies, on the budget this gate enforces. The machine they were read on is named once, in
 * {@link de.splatgames.aether.connex.benchmarks the documentation of this package}, and is not
 * restated here: a machine written down in two places is a machine that is updated in one.
 *
 * <h2>Is the comparison fair</h2>
 *
 * <p>Item by item, what the bare-Netty side does to be the same protocol rather than a cheaper one:
 *
 * <ul>
 *   <li><b>Canonical variable-length framing.</b> The length prefix is a plain {@code VarInt} of at
 *       most three bytes, seven payload bits a byte, refused when it reaches a fourth byte and
 *       refused when it spells its value in more bytes than the value needs. A fixed four-byte
 *       big-endian length - Netty's own tutorial shape - would be a different protocol with neither
 *       the loop nor the canonicity check in it, and a hand-rolled reader that stops at "well
 *       formed" does less work than this framework does on every frame rather than only on a
 *       malformed one.</li>
 *   <li><b>The maximum checked before anything waits on the payload.</b> A declared frame length
 *       above the connection's own maximum is refused the moment it has been read, before a byte of
 *       payload has been waited for.</li>
 *   <li><b>The maximum checked before the allocation, inside the packet too.</b> The byte array's
 *       declared length is compared against its limit before {@code new byte[length]} runs and
 *       before the buffer is asked for the bytes. The idiomatic Netty spelling of that field is
 *       {@code int len = buf.readInt(); byte[] b = new byte[len]; buf.readBytes(b);} - it compiles,
 *       it works on well-formed input, and it has skipped the check this framework's whole "no read
 *       without a limit" rule exists for. Writing it that way here would have hidden the framework's
 *       advantage on the one point it most wants measured.</li>
 *   <li><b>The trailing-bytes check.</b> After the packet is decoded the frame must be empty, or the
 *       connection ends. This is the easiest check to omit by accident: a hand-rolled decode that
 *       reads the fields it expects and returns has quietly dropped one comparison this framework
 *       makes on every packet, and given every id as many wire encodings as there are ways to pad
 *       it.</li>
 *   <li><b>An id the protocol does not register ends the connection.</b> Both sides have that
 *       branch and neither takes it on the measured frame, so both pay the comparison and neither
 *       pays the branch. That both sides have it is checked by driving an unregistered id through
 *       each of them before anything is measured.</li>
 *   <li><b>Zero-copy delivery.</b> A frame is handed downstream as a retained slice and an empty
 *       frame as the shared empty buffer, on both sides. Copying each frame into a fresh array would
 *       have been an allocation this framework's framing layer does not make, charged to the side
 *       that does not make it either.</li>
 *   <li><b>The same failure policy.</b> A malformed frame is not resynchronized past on either side:
 *       the cumulated bytes are discarded, the violation is fired at the pipeline as itself, the
 *       channel closes, and every later read is thrown away while the close is in flight.</li>
 * </ul>
 *
 * <p>The opposite error is just as easy and does not announce itself either, so: the bare-Netty side
 * does no work this framework does not do. A short read is not a violation and not a copy - the
 * reader index rewinds and the bytes wait, exactly as the framework's own decoder waits - and the
 * cumulation both sides sit on is {@code ByteToMessageDecoder}'s own, so neither side pays a
 * different buffer-growth profile than the other. The two sides do not draw the throw-site line the
 * same way, though, and the honest statement is the asymmetry rather than its absence: this
 * framework's canonicity refusal throws from inside {@code PacketBuffer.requireCanonical}, while its
 * over-long and underrun refusals are built by a helper and thrown at the call site. The bare-Netty
 * side in this file splits it differently - both its over-long and canonicity refusals throw from
 * inside {@code varIntOrIncomplete} itself, and only its underrun refusal throws at the call site in
 * {@code readVarInt}. Neither side is uniformly one shape, so this file makes no claim that either
 * gets or lacks an inlining advantage over the other on this point.
 *
 * <p><b>Where this is not certain.</b> Four things are not the same on the two sides. The framework
 * resolves a packet id through a frozen per-phase table where the bare side uses a comparison
 * against its one known id; with a single registered id neither allocates for the lookup, so the
 * figures are unaffected, but a protocol with many ids in many phases is not what this ratio was
 * read over. The framework's install also adds an outbound frame encoder and asks for its event loop
 * to be watched, neither of which runs on the path measured here; no allocation is attributable to
 * them and none is claimed. The rejection path - the flight-recorder event and the throttled
 * diagnostic line the dispatcher can emit when a packet is refused - is off by default and never
 * reached by a frame that is delivered, so it is outside this figure entirely rather than being
 * averaged into it. And the framework's decoder refuses a frame limit above the largest length a
 * three-byte prefix can spell, where the bare one refuses only a non-positive limit: that check runs
 * once when a connection is built, answers a developer's mistake rather than a peer's, and is on no
 * frame's path.
 *
 * <p>{@code BareFrameDecoder} and {@code BareDispatcher} below are package-private with
 * package-private constructors, matching everything else in this file that exists only to be
 * measured rather than reused, so the snippet naming them compiles inside this package and nowhere
 * else. It documents the shape of the bare-Netty side rather than doubling as a usage example a
 * caller outside this package could paste and compile.
 *
 * {@snippet lang=java :
 * // What the bare-Netty side is: two handlers, no framework, the same grammar.
 * EmbeddedChannel channel = new EmbeddedChannel(
 *         new NettyBaselineBenchmark.BareFrameDecoder(NettyBaselineBenchmark.MAX_FRAME_LENGTH),
 *         new NettyBaselineBenchmark.BareDispatcher());
 * channel.pipeline().fireChannelRead(Unpooled.wrappedBuffer(frame));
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
// The fork is told the leak detection level rather than left to inherit one. Both paths run buffers
// through the channel's own allocator, which is exactly what the detector wraps, and at PARANOID its
// trace records cost about 2208 bytes a read - two orders of magnitude above either budget below,
// and a figure about the detector rather than about a frame. It would also land on both sides at
// once, which is the worse failure here: a large common term drags any ratio towards one.
@Fork(value = 1, jvmArgsAppend = {"-Dio.netty.leakDetection.level=disabled"})
public class NettyBaselineBenchmark {

    /**
     * The largest frame either pipeline accepts, in bytes.
     *
     * <p>A frame limit is a required argument of both spellings of this framing layer, this file's
     * own included, so it is stated rather than defaulted.
     */
    public static final int MAX_FRAME_LENGTH = 2048;

    /**
     * The largest byte array either side's packet decode will accept, in bytes.
     *
     * <p>Checked against the declared length before the array is created, on both sides. This is the
     * bound whose absence on a hand-written decode is the single likeliest way this comparison would
     * have been made flattering.
     */
    public static final int MAX_PAYLOAD_BYTES = 64;

    // Where each listener leaves the packet it was handed: static fields the compiler cannot follow,
    // so that the one object each measurement insists on seeing cannot be scalar-replaced away. Two
    // of them rather than one shared field, because a shared one would make each side's delivery
    // observable to the other and neither side would be measuring only itself.
    static @Nullable Measurement deliveredThroughConnex;

    static @Nullable BareMeasurement deliveredThroughBareNetty;

    private static final Logger LOG = Logger.getLogger(NettyBaselineBenchmark.class.getName());

    private static final String ALLOCATION_PER_OPERATION = "gc.alloc.rate.norm";

    private static final String THROUGH_CONNEX = "deliverOneFrameThroughConnex";

    private static final String THROUGH_BARE_NETTY = "deliverOneFrameThroughBareNetty";

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final int PACKET_ID = 0x05;

    private static final int UNREGISTERED_PACKET_ID = 0x06;

    private static final int PAYLOAD_VALUE = 0x2A;

    private static final int PAYLOAD_BYTES = 16;

    // The wire grammar both sides read, spelled out here because the bare-Netty side may not reach
    // the framework's own reader to borrow it. Three bytes, seven payload bits each, high bit
    // continues.
    private static final int VAR_INT_MAX_BYTES = 3;

    private static final int CONTINUATION_BIT = 0x80;

    private static final int PAYLOAD_MASK = 0x7F;

    private static final int PAYLOAD_BITS = 7;

    private static final int VAR_INT_INCOMPLETE = -1;

    /**
     * The smallest move this metric can express, in bytes an operation.
     *
     * <p>Every ceiling below sits this far above the reading it was taken from, which is less than
     * one object header on every layout this class has run under. {@code gc.alloc.rate.norm} is
     * object-layout arithmetic over an operation count rather than a wall-clock figure, so a band
     * wider than a header is a band that misses the one object this gate exists to notice.
     */
    private static final double SMALLEST_MOVE_THE_METRIC_CAN_EXPRESS = 8.0d;

    /**
     * What one frame costs through this framework, in bytes an operation.
     *
     * <p>Read on the machine this package's own documentation names, one fork, five warmup and five
     * measurement iterations of one second, with no JVM flags beyond the leak detector line above.
     */
    private static final double CONNEX_RECORDED = 160.00d;

    /**
     * What the same frame costs through the hand-written Netty pipeline, in bytes an operation, read
     * in the same run and on the same machine.
     */
    private static final double BARE_NETTY_RECORDED = 160.00d;

    /**
     * The floor both budgets sit on, in bytes an operation.
     *
     * <p>Every one of these operations has to produce the sixteen-byte array the frame carries and
     * the packet record that holds it, whichever side produced it, and that is already more than
     * this. A ceiling alone is passed by a path that decoded nothing, because a path that delivers
     * nothing allocates nothing, and on a ratio that failure is worse still: two emptied paths
     * divide to a perfectly respectable one.
     */
    private static final double SMALLEST_THE_PATH_CAN_BE = 48.0d;

    /**
     * The budget each side's allocation per operation has to land inside.
     *
     * <p>Both sides read <b>160 bytes an operation</b> on the machine this package's own
     * documentation names, and both ceilings are that reading plus the smallest move the metric can
     * express. The difference between them is this framework's overhead over the same protocol
     * written by hand, and it is <b>zero bytes a frame</b>: everything the installed pipeline
     * allocates on the way from a wrapped buffer to a delivered packet, the hand-written one
     * allocates too.
     *
     * <p>That zero is a reading rather than a promise, and the second reading is what says so. The
     * framework makes two {@code PacketBuffer} views on this path, one in the framing layer and one
     * in the dispatch, and they cost nothing here because C2 inlines the variable-length read into
     * the decode and scalar-replaces them. Under {@code -XX:-DoEscapeAnalysis} the same run reads
     * 192 against the bare side's unchanged 160 - two views of sixteen bytes each, exactly - which
     * is both the proof that the zero is scalar replacement rather than an absent allocation and the
     * bill this path pays whenever that read stops being inlined. Sixteen bytes a view is a real
     * change in what a frame costs, so it is meant to fail the ceiling below rather than be
     * pre-absorbed into a band wide enough to hide it.
     *
     * <p>Two-sided on purpose. The ceiling is what notices an object added to a path. The floor is
     * what an emptied path fails, and on a comparison it matters twice over: a single allocation
     * gate is passed by a decode that decoded nothing, and a ratio is passed by two of them.
     */
    private static final Map<String, Budget> BUDGETS = Map.of(
            THROUGH_CONNEX, new Budget(SMALLEST_THE_PATH_CAN_BE,
                    CONNEX_RECORDED + SMALLEST_MOVE_THE_METRIC_CAN_EXPRESS, CONNEX_RECORDED),
            THROUGH_BARE_NETTY, new Budget(SMALLEST_THE_PATH_CAN_BE,
                    BARE_NETTY_RECORDED + SMALLEST_MOVE_THE_METRIC_CAN_EXPRESS, BARE_NETTY_RECORDED));

    /**
     * What this framework costs over the same protocol written directly on Netty, as a ratio of the
     * two figures above: {@code 160.00 / 160.00 = 1.000}.
     *
     * <p>The band around it is derived from the two budgets rather than chosen, so that the ratio is
     * gated exactly as tightly as the figures it is made of, and the band is closed at both ends: the
     * comparisons below are strict, so a numerator exactly one smallest-move above the recorded figure
     * still passes the ceiling, and only a numerator more than one smallest-move too large fails it -
     * the same shape applies to the floor and the denominator. Both bounds are needed. A ratio that has
     * fallen is not automatically good news - the usual way to reach one is for the bare-Netty side to
     * have gained an allocation, which says this comparison got easier rather than that this framework
     * got cheaper.
     *
     * <p>The ratio is of whole operations, and both of them include the buffer wrapper the benchmark
     * method itself makes. A term that appears on both sides drags any ratio towards one, so a ratio
     * always understates relative overhead by as much as the shared term costs, and the difference
     * recorded on {@link #BUDGETS} is the quantity that term cancels out of entirely. Here that
     * makes no odds - a difference of zero divides to one whatever is shared - but it is why the
     * difference is the figure to quote the moment either side stops matching the other, and it is
     * why this ratio is not the same claim as "the framework costs nothing to run".
     */
    private static final double RATIO_RECORDED = CONNEX_RECORDED / BARE_NETTY_RECORDED;

    private static final double RATIO_CEILING =
            (CONNEX_RECORDED + SMALLEST_MOVE_THE_METRIC_CAN_EXPRESS) / BARE_NETTY_RECORDED;

    private static final double RATIO_FLOOR =
            CONNEX_RECORDED / (BARE_NETTY_RECORDED + SMALLEST_MOVE_THE_METRIC_CAN_EXPRESS);

    private byte[] frame;

    private EmbeddedChannel connexChannel;

    private ChannelPipeline connexPipeline;

    private CountingListener connexListener;

    private EmbeddedChannel bareChannel;

    private ChannelPipeline barePipeline;

    private BareDispatcher bareDispatcher;

    /**
     * Creates the state one trial is measured against.
     *
     * <p>JMH constructs this itself, once per trial, through the subclass its processor generates,
     * which is why it is public and why the class is not final. Nothing is built here: both
     * pipelines and the frame they read are set up in {@link #installBothPipelinesAndEncodeTheFrame()},
     * which JMH calls after construction and before the first measured operation.
     */
    public NettyBaselineBenchmark() {
    }

    /**
     * Checks that both sides read the same frames the same way, then measures them and fails if
     * either figure or their ratio left its recorded band.
     *
     * <p>Exits normally when everything landed inside its budget, and throws otherwise. Six things
     * are checked here and none of them is a duration: that both pipelines agree, frame for frame, on
     * every well-formed and malformed input this class knows how to build; that a well-formed frame
     * sitting behind a refusal in the same read stays undelivered on both sides; that JMH found and
     * ran both benchmarks; that each one's allocation per operation is at or above its floor and at or
     * below its ceiling; and that the ratio of the two is inside the band those budgets imply. A
     * seventh is checked inside the forked JVM, where this method cannot see it: the trial ends by
     * refusing a run in which no frame reached either listener.
     *
     * @param args ignored; the run is configured here rather than from the command line, because a
     *             gate whose thresholds can be argued away on the command line is not a gate
     * @throws RunnerException       if JMH itself could not complete the run, which includes a trial
     *                               that ended with nothing having been delivered
     * @throws IllegalStateException if the two pipelines answered differently for some frame, if a
     *                               benchmark this class declares did not run, or if a figure or the
     *                               ratio landed outside its recorded band
     */
    public static void main(final String @NotNull [] args) throws RunnerException {
        bothPipelinesAnswerAlikeForEveryFrame();
        theRefusalLatchStaysLatchedOnBothSides();

        final Collection<RunResult> results = new Runner(new OptionsBuilder()
                .include(NettyBaselineBenchmark.class.getName() + "\\.")
                .addProfiler(GCProfiler.class)
                .shouldFailOnError(true)
                .build())
                .run();

        everyBenchmarkThisClassDeclaresActuallyRan(results);
        allocationPerOperationIsWithinItsRecordedBudget(results);
        theOverheadRatioIsWithinTheBandItsBudgetsImply(results);
    }

    /**
     * Installs both pipelines on their own {@code EmbeddedChannel} and encodes the one frame every
     * operation delivers.
     *
     * <p>An {@code EmbeddedChannel} is registered, answers for its own event loop from any thread
     * and has a peer address, which is the whole of what an install demands, so no event loop and no
     * socket are involved in either figure.
     */
    @Setup(Level.Trial)
    public void installBothPipelinesAndEncodeTheFrame() {
        this.connexListener = new CountingListener();
        this.connexChannel = new EmbeddedChannel();
        ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(this.connexChannel, (phase, connection) -> this.connexListener);
        this.connexPipeline = this.connexChannel.pipeline();

        this.bareDispatcher = new BareDispatcher();
        this.bareChannel = new EmbeddedChannel(new BareFrameDecoder(MAX_FRAME_LENGTH), this.bareDispatcher);
        this.barePipeline = this.bareChannel.pipeline();

        this.frame = frameOf(bodyOf(PACKET_ID, PAYLOAD_VALUE, payloadBytes()));
    }

    /**
     * Fails the trial if neither pipeline turned a frame into a packet, then releases both channels.
     *
     * <p>Only one of the two ever delivers anything in a given trial, because JMH measures one
     * benchmark method at a time against its own instance of this state, so what is refused here is
     * a trial in which nothing at all happened rather than one in which one side stayed quiet.
     *
     * @throws IllegalStateException if not one frame reached either listener, which is what an
     *                               allocation figure alone cannot tell from a path that got cheaper
     */
    @TearDown(Level.Trial)
    public void refuseATrialInWhichNoFrameBecameAPacket() {
        try {
            this.connexChannel.checkException();
            this.bareChannel.checkException();
            if (this.connexListener.received == 0L && this.bareDispatcher.received == 0L) {
                throw new IllegalStateException("Not one frame reached either listener, so this trial "
                        + "measured pipelines that delivered nothing. An allocation ceiling cannot "
                        + "tell that from a path that got cheaper, and a ratio cannot tell it at all: "
                        + "two paths that allocate nothing divide to a respectable-looking number.");
            }
        } finally {
            try {
                this.connexChannel.finishAndReleaseAll();
            } finally {
                this.bareChannel.finishAndReleaseAll();
            }
        }
    }

    /**
     * Hands one whole frame to the pipeline this framework installed.
     *
     * <p>The buffer is wrapped around a shared array rather than copied, so the wrapper is the only
     * thing this method adds to the figure the pipeline produces - and the method beside it adds
     * exactly the same one. The pipeline takes ownership of it and releases it, the way it releases
     * what a socket hands it.
     *
     * @return the running delivery count, returned so that the work cannot be eliminated as dead
     */
    @Benchmark
    public long deliverOneFrameThroughConnex() {
        this.connexPipeline.fireChannelRead(Unpooled.wrappedBuffer(this.frame));
        return this.connexListener.received;
    }

    /**
     * Hands the same frame, wrapped the same way, to the pipeline written here on Netty alone.
     *
     * @return the running delivery count, returned so that the work cannot be eliminated as dead
     */
    @Benchmark
    public long deliverOneFrameThroughBareNetty() {
        this.barePipeline.fireChannelRead(Unpooled.wrappedBuffer(this.frame));
        return this.bareDispatcher.received;
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(PLAY)
                .declareInitialPhase(PLAY)
                .register(PLAY, PacketDirection.TO_ACCEPTOR, PACKET_ID,
                        Measurement.class, MeasurementListener.class, new MeasurementCodec())
                .build();
    }

    // Both sides read bytes this framework's own writer produced. A fixture spelled twice is a
    // fixture that can disagree with itself, and a bare-Netty side reading bytes of its own making
    // would be reading its own dialect rather than this protocol.
    private static byte @NotNull [] frameOf(final byte @NotNull [] body) {
        final ByteBuf framed = Unpooled.buffer(body.length + VAR_INT_MAX_BYTES);
        try {
            PacketBuffer.wrapping(framed).writeVarInt(body.length);
            framed.writeBytes(body);
            return drain(framed);
        } finally {
            framed.release();
        }
    }

    private static byte @NotNull [] bodyOf(final int packetId, final int value,
                                           final byte @NotNull [] payload) {
        final ByteBuf body = Unpooled.buffer(payload.length + 8);
        try {
            final PacketBuffer written = PacketBuffer.wrapping(body);
            written.writeVarInt(packetId);
            written.writeVarInt(value);
            written.writeByteArray(payload);
            return drain(body);
        } finally {
            body.release();
        }
    }

    // A byte array one longer than the limit, with every one of those bytes actually present. The
    // bytes matter: a frame that declares more than it carries is refused by any decode that checks
    // what has arrived, so it says nothing about whether the limit itself is there - and the limit
    // is precisely the check a hand-written decode is likeliest not to have. Only a peer that sends
    // the bytes tells the two apart, and a side missing the limit answers this frame with a packet.
    private static byte @NotNull [] bodyDeclaringAPayloadAboveItsLimit() {
        return bodyDeclaringAPayloadOf(MAX_PAYLOAD_BYTES + 1, MAX_PAYLOAD_BYTES + 1);
    }

    // The other half of that pair: a length within the limit, and fewer bytes behind it than it
    // names.
    private static byte @NotNull [] bodyDeclaringAPayloadItDoesNotCarry() {
        return bodyDeclaringAPayloadOf(PAYLOAD_BYTES, PAYLOAD_BYTES - 4);
    }

    private static byte @NotNull [] bodyDeclaringAPayloadOf(final int declared, final int present) {
        final ByteBuf body = Unpooled.buffer(present + 8);
        try {
            final PacketBuffer written = PacketBuffer.wrapping(body);
            written.writeVarInt(PACKET_ID);
            written.writeVarInt(PAYLOAD_VALUE);
            written.writeVarInt(declared);
            body.writeBytes(new byte[present]);
            return drain(body);
        } finally {
            body.release();
        }
    }

    private static byte @NotNull [] varIntOf(final int value) {
        final ByteBuf encoded = Unpooled.buffer(VAR_INT_MAX_BYTES);
        try {
            PacketBuffer.wrapping(encoded).writeVarInt(value);
            return drain(encoded);
        } finally {
            encoded.release();
        }
    }

    private static byte @NotNull [] drain(final @NotNull ByteBuf buffer) {
        final byte[] bytes = new byte[buffer.readableBytes()];
        buffer.readBytes(bytes);
        return bytes;
    }

    private static byte @NotNull [] payloadBytes() {
        final byte[] payload = new byte[PAYLOAD_BYTES];
        for (int index = 0; index < payload.length; index++) {
            payload[index] = (byte) index;
        }
        return payload;
    }

    private static byte @NotNull [] followedBy(final byte @NotNull [] body, final byte extra) {
        final byte[] longer = Arrays.copyOf(body, body.length + 1);
        longer[body.length] = extra;
        return longer;
    }

    /**
     * Drives every frame this class can build through both pipelines and refuses any disagreement.
     *
     * <p>This is what turns "the same bounds checks" from a claim about the shape of the code into
     * something a run can fail. Each probe is fed to a fresh pipeline of each kind, and the two have
     * to answer with the same delivery count, the same channel state and the same packet - so a
     * bare-Netty side that accepted a non-canonical length prefix or a non-canonical packet id, a
     * frame above the limit, an over-long array, a trailing byte or an unregistered id would fail here
     * rather than quietly publish a flattering ratio, and so would a side that answered eagerly for
     * bytes that should have made it wait.
     *
     * @throws IllegalStateException if the two pipelines answered differently, or if either answered
     *                               something other than what the probe expects
     */
    private static void bothPipelinesAnswerAlikeForEveryFrame() {
        for (final Probe probe : probes()) {
            final Outcome connex = readThroughConnex(probe.bytes());
            final Outcome bareNetty = readThroughBareNetty(probe.bytes());
            LOG.info(() -> probe.what() + ": Aether Connex " + connex + ", bare Netty " + bareNetty);
            if (!connex.equals(bareNetty)) {
                throw new IllegalStateException("Given " + probe.what() + ", this framework answered "
                        + connex + " and the hand-written Netty pipeline answered " + bareNetty
                        + ". The two sides are not reading the same protocol, so no ratio taken over "
                        + "them is a statement about this framework's overhead.");
            }
            if (!connex.equals(probe.expected())) {
                throw new IllegalStateException("Given " + probe.what() + ", both sides answered "
                        + connex + " where " + probe.expected() + " was expected. The two agree with "
                        + "each other and neither agrees with the protocol.");
            }
        }
    }

    /**
     * Fires a malformed frame immediately followed by a well-formed one, both already sitting in the
     * cumulation buffer of one {@code fireChannelRead} call, and refuses a run in which the
     * well-formed frame behind the refusal was delivered anyway.
     *
     * <p>{@code ctx.close()} schedules a close; it does not unwind the stack the refusal was thrown
     * from, and {@code ByteToMessageDecoder} keeps calling {@code decode()} on whatever is left in the
     * cumulation buffer within that same call. Two separate {@code fireChannelRead} calls would not
     * exercise this at all - {@code EmbeddedChannel} stops delivering to a closed channel's pipeline
     * before the second call is even made, which this method's own first attempt at the check
     * confirmed by passing when it should not have. Both frames have to arrive already concatenated
     * in the one buffer that is still being decoded when the refusal fires, which is what a decoder
     * or dispatcher missing its own {@code refused} latch would otherwise keep decoding.
     *
     * @throws IllegalStateException if either side delivered the well-formed frame that sat behind a
     *                               refusal in the same read
     */
    private static void theRefusalLatchStaysLatchedOnBothSides() {
        final byte[] malformed =
                frameOf(bodyOf(UNREGISTERED_PACKET_ID, PAYLOAD_VALUE, payloadBytes()));
        final byte[] wellFormed = frameOf(bodyOf(PACKET_ID, PAYLOAD_VALUE, payloadBytes()));
        final byte[] bothFramesInOneRead = concat(malformed, wellFormed);

        final CountingListener connexListener = new CountingListener();
        final EmbeddedChannel connexChannel = new EmbeddedChannel();
        ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(connexChannel, (phase, connection) -> connexListener);
        final long connexDelivered =
                fireOneReadAndCountDeliveries(connexChannel, bothFramesInOneRead, () -> connexListener.received);

        final BareDispatcher bareDispatcher = new BareDispatcher();
        final EmbeddedChannel bareChannel =
                new EmbeddedChannel(new BareFrameDecoder(MAX_FRAME_LENGTH), bareDispatcher);
        final long bareDelivered =
                fireOneReadAndCountDeliveries(bareChannel, bothFramesInOneRead, () -> bareDispatcher.received);

        if (connexDelivered != 0L || bareDelivered != 0L) {
            throw new IllegalStateException("A well-formed frame sitting behind a refusal in the same "
                    + "read was delivered anyway: this framework delivered " + connexDelivered + " and "
                    + "the hand-written Netty pipeline delivered " + bareDelivered + ", where both "
                    + "should have discarded it once the frame ahead of it was refused.");
        }
    }

    private static long fireOneReadAndCountDeliveries(final @NotNull EmbeddedChannel channel,
                                                       final byte @NotNull [] bytes,
                                                       final @NotNull LongSupplier delivered) {
        try {
            channel.pipeline().fireChannelRead(Unpooled.wrappedBuffer(bytes));
            return delivered.getAsLong();
        } finally {
            try {
                channel.checkException();
            } catch (final Throwable expectedFromTheMalformedFrame) {
                // The frame ahead of the well-formed one is malformed on purpose; its refusal is
                // what this method tests.
            } finally {
                channel.finishAndReleaseAll();
            }
        }
    }

    private static @NotNull List<Probe> probes() {
        final Outcome refused = new Outcome(0L, false, true, "none");
        final byte[] wholeBody = bodyOf(PACKET_ID, PAYLOAD_VALUE, payloadBytes());
        final byte[] wholeFrame = frameOf(wholeBody);
        final List<Probe> probes = new ArrayList<>();
        probes.add(new Probe("a whole frame", wholeFrame,
                new Outcome(1L, true, false, render(PAYLOAD_VALUE, payloadBytes()))));
        // A non-canonical length prefix in front of an otherwise well-formed body: 0x93 0x00 spells
        // 19 in two bytes, and 19 needs one, and 19 is also the true length of wholeBody. A reader
        // that skipped canonicity would read the same length a canonical reader would have read,
        // wait for the same nineteen bytes, find them all present and deliver - so unlike the frame
        // this probe used to carry, a mutant missing the canonicity check answers "delivered" here
        // rather than landing on "refused" by some unrelated branch.
        probes.add(new Probe("a frame length spelled in more bytes than it needs",
                concat(new byte[]{(byte) 0x93, 0x00}, wholeBody), refused));
        // A non-canonical packet id inside an otherwise well-formed frame: 0x85 0x00 spells 5 in two
        // bytes where 5 needs one, in place of wholeBody's single-byte id. The rest of wholeBody
        // still decodes cleanly behind it, so a reader that skipped id canonicity delivers the
        // packet instead of refusing it - the same shape of gap as the length-prefix probe above,
        // at the dispatch layer instead of the framing layer.
        probes.add(new Probe("a packet id spelled in more bytes than it needs",
                frameOf(concat(new byte[]{(byte) 0x85, 0x00},
                        Arrays.copyOfRange(wholeBody, 1, wholeBody.length))), refused));
        // Three continuation bytes: the cap is reached before a fourth byte is read, so the fourth
        // is never read at all.
        probes.add(new Probe("a frame length that never ends",
                new byte[]{(byte) 0x80, (byte) 0x80, (byte) 0x80}, refused));
        // The prefix alone, with no payload behind it: a side that waited for the bytes before
        // checking the limit would answer nothing here instead of refusing.
        probes.add(new Probe("a frame longer than this connection accepts",
                varIntOf(MAX_FRAME_LENGTH + 1), refused));
        probes.add(new Probe("a packet id this phase does not register",
                frameOf(bodyOf(UNREGISTERED_PACKET_ID, PAYLOAD_VALUE, payloadBytes())), refused));
        probes.add(new Probe("a payload longer than the read accepts",
                frameOf(bodyDeclaringAPayloadAboveItsLimit()), refused));
        probes.add(new Probe("a payload shorter than it declared",
                frameOf(bodyDeclaringAPayloadItDoesNotCarry()), refused));
        probes.add(new Probe("a byte left over after the packet body",
                frameOf(followedBy(wholeBody, (byte) 0x7F)), refused));
        // The first half of a well-formed frame, with the rest not yet arrived. Neither delivered
        // nor refused: the bytes wait, the way the javadoc above claims and nothing else here checks.
        // A side that answered eagerly instead of waiting - refusing outright or rewinding and then
        // refusing anyway - would fail this probe rather than pass it by accident.
        probes.add(new Probe("half of a well-formed frame",
                Arrays.copyOf(wholeFrame, wholeFrame.length / 2), new Outcome(0L, true, false, "none")));
        return probes;
    }

    private static byte @NotNull [] concat(final byte @NotNull [] first, final byte @NotNull [] second) {
        final byte[] combined = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, combined, first.length, second.length);
        return combined;
    }

    private static @NotNull Outcome readThroughConnex(final byte @NotNull [] bytes) {
        deliveredThroughConnex = null;
        final CountingListener listener = new CountingListener();
        final EmbeddedChannel channel = new EmbeddedChannel();
        ConnexChannel.forProtocol(protocol(), PacketDirection.TO_ACCEPTOR, MAX_FRAME_LENGTH)
                .install(channel, (phase, connection) -> listener);
        return readOneMessage(channel, bytes, () -> listener.received,
                () -> render(deliveredThroughConnex));
    }

    private static @NotNull Outcome readThroughBareNetty(final byte @NotNull [] bytes) {
        deliveredThroughBareNetty = null;
        final BareDispatcher dispatcher = new BareDispatcher();
        final EmbeddedChannel channel =
                new EmbeddedChannel(new BareFrameDecoder(MAX_FRAME_LENGTH), dispatcher);
        return readOneMessage(channel, bytes, () -> dispatcher.received,
                () -> render(deliveredThroughBareNetty));
    }

    private static @NotNull Outcome readOneMessage(final @NotNull EmbeddedChannel channel,
                                                   final byte @NotNull [] bytes,
                                                   final @NotNull LongSupplier delivered,
                                                   final @NotNull Supplier<String> packet) {
        try {
            channel.pipeline().fireChannelRead(Unpooled.wrappedBuffer(bytes));
            // Reading it clears it, which is why it is read before the close below rather than
            // after: finishAndReleaseAll would otherwise rethrow the violation this probe expects.
            return new Outcome(delivered.getAsLong(), channel.isOpen(), aRefusalWasRecorded(channel),
                    packet.get());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static boolean aRefusalWasRecorded(final @NotNull EmbeddedChannel channel) {
        try {
            channel.checkException();
            return false;
        } catch (final Throwable refusal) {
            return true;
        }
    }

    private static @NotNull String render(final @Nullable Measurement packet) {
        return packet == null ? "none" : render(packet.value(), packet.payload());
    }

    private static @NotNull String render(final @Nullable BareMeasurement packet) {
        return packet == null ? "none" : render(packet.value(), packet.payload());
    }

    private static @NotNull String render(final int value, final byte @NotNull [] payload) {
        return value + ":" + payload.length + ":" + Arrays.hashCode(payload);
    }

    private static void everyBenchmarkThisClassDeclaresActuallyRan(
            final @NotNull Collection<RunResult> results) {
        if (results.size() != BUDGETS.size()) {
            throw new IllegalStateException("JMH measured " + results.size() + " of the "
                    + BUDGETS.size() + " benchmarks this class declares. A run that measured only "
                    + "one side still finishes and still reports success, and there is then no "
                    + "second figure to divide by; the usual causes are a method that lost its "
                    + "@Benchmark annotation and a stale target directory whose META-INF/BenchmarkList "
                    + "predates a rename. A module compiled without the compiler plugin's proc "
                    + "parameter produces no list at all and is refused before this check runs, "
                    + "which is why this module's own pom sets that parameter.");
        }
    }

    private static void allocationPerOperationIsWithinItsRecordedBudget(
            final @NotNull Collection<RunResult> results) {
        for (final RunResult result : results) {
            final String name = benchmarkName(result);
            final Budget budget = BUDGETS.get(name);
            if (budget == null) {
                throw new IllegalStateException("The run measured " + name + ", which has no "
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

    private static void theOverheadRatioIsWithinTheBandItsBudgetsImply(
            final @NotNull Collection<RunResult> results) {
        final double connex = figureFor(results, THROUGH_CONNEX);
        final double bareNetty = figureFor(results, THROUGH_BARE_NETTY);
        if (bareNetty <= 0.0d) {
            throw new IllegalStateException("The bare-Netty side allocated " + bareNetty + " bytes an "
                    + "operation, and this framework's overhead is expressed as a ratio against it. "
                    + "A side that allocates nothing has stopped decoding the frame rather than got "
                    + "faster at it, and dividing by it would publish an infinity.");
        }
        final double ratio = connex / bareNetty;
        LOG.info(() -> String.format(Locale.ROOT, "overhead over bare Netty: %.4f bytes an operation "
                        + "against %.4f, a difference of %.4f and a ratio of %.4f, recorded %.4f, "
                        + "band %.4f to %.4f",
                connex, bareNetty, connex - bareNetty, ratio, RATIO_RECORDED, RATIO_FLOOR,
                RATIO_CEILING));
        if (ratio > RATIO_CEILING) {
            throw new IllegalStateException("This framework allocated " + ratio + " times what the "
                    + "hand-written Netty pipeline allocated for the same frame, above the ceiling of "
                    + RATIO_CEILING + " the recorded ratio of " + RATIO_RECORDED + " implies. The "
                    + "overhead this project publishes has grown.");
        }
        if (ratio < RATIO_FLOOR) {
            throw new IllegalStateException("This framework allocated " + ratio + " times what the "
                    + "hand-written Netty pipeline allocated for the same frame, below the floor of "
                    + RATIO_FLOOR + " the recorded ratio of " + RATIO_RECORDED + " implies. The check "
                    + "above already refused a bare-Netty side that rose past its own recorded "
                    + "ceiling, so reaching this floor with both figures still inside their own "
                    + "budgets means the two readings moved apart without either one crossing its own "
                    + "bound - a changed comparison, not evidence that this framework got cheaper on "
                    + "the same work.");
        }
    }

    private static double figureFor(final @NotNull Collection<RunResult> results,
                                    final @NotNull String benchmark) {
        for (final RunResult result : results) {
            if (benchmark.equals(benchmarkName(result))) {
                return allocationPerOperation(result);
            }
        }
        throw new IllegalStateException("The run holds no result for " + benchmark + ", so there is "
                + "nothing to take a ratio of. Both sides are measured in one run precisely so that "
                + "one figure cannot be missing while the other is reported.");
    }

    private static @NotNull String benchmarkName(final @NotNull RunResult result) {
        final String benchmark = result.getParams().getBenchmark();
        return benchmark.substring(benchmark.lastIndexOf('.') + 1);
    }

    // GCProfiler adds gc.alloc.rate.norm only when the allocation it measured was non-zero, so the
    // key is missing on exactly the outcome a gate on allocation most wants to see. Absent is zero,
    // and reading it by key without saying so is a NullPointerException on the best possible run.
    private static double allocationPerOperation(final @NotNull RunResult result) {
        final @Nullable Result<?> allocated =
                result.getSecondaryResults().get(ALLOCATION_PER_OPERATION);
        return allocated == null ? 0.0d : allocated.getScore();
    }

    // The bare-Netty VarInt reader. Byte for byte the grammar this framework's own reader enforces:
    // at most three bytes, the cap tested before the byte is read so the reader index never advances
    // past it, and the encoding refused unless it is the shortest spelling of its value. Canonicity
    // is checked on every frame rather than only on a malformed one, so a reader that skipped it
    // would be doing less work than this framework does on the measured path itself.
    private static int varIntOrIncomplete(final @NotNull ByteBuf in) {
        int value = 0;
        int bytesRead = 0;
        while (true) {
            if (bytesRead == VAR_INT_MAX_BYTES) {
                throw new BareViolation("A VarInt spans at most " + VAR_INT_MAX_BYTES
                        + " bytes, and this one reaches a fourth.");
            }
            if (in.readableBytes() < Byte.BYTES) {
                return VAR_INT_INCOMPLETE;
            }
            final int encoded = in.readByte();
            value |= (encoded & PAYLOAD_MASK) << (PAYLOAD_BITS * bytesRead);
            bytesRead++;
            if ((encoded & CONTINUATION_BIT) == 0) {
                break;
            }
        }
        final int minimal = minimalVarIntBytes(value);
        if (bytesRead != minimal) {
            throw new BareViolation("A VarInt spelled " + value + " in " + bytesRead
                    + " bytes, and that value needs " + minimal + ".");
        }
        return value;
    }

    private static int readVarIntIfComplete(final @NotNull ByteBuf in) {
        final int start = in.readerIndex();
        final int value = varIntOrIncomplete(in);
        if (value == VAR_INT_INCOMPLETE) {
            in.readerIndex(start);
        }
        return value;
    }

    // Inside a frame every byte has already arrived, so an encoding that runs out is a truncated
    // field rather than a slow socket - the same split this framework's buffer makes between its two
    // readers, and the reason the framing layer above can wait for free where this one refuses.
    private static int readVarInt(final @NotNull ByteBuf in) {
        final int value = varIntOrIncomplete(in);
        if (value == VAR_INT_INCOMPLETE) {
            throw new BareViolation("A VarInt ran past the end of the frame.");
        }
        return value;
    }

    private static int minimalVarIntBytes(final int value) {
        if (value < (1 << PAYLOAD_BITS)) {
            return 1;
        }
        if (value < (1 << (PAYLOAD_BITS * 2))) {
            return 2;
        }
        return VAR_INT_MAX_BYTES;
    }

    interface MeasurementListener extends PacketListener {

        void onMeasurement(@NotNull Measurement packet);
    }

    record Measurement(int value, byte @NotNull [] payload) implements Packet<MeasurementListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.value);
            buffer.writeByteArray(this.payload);
        }

        @Override
        public void handle(final @NotNull MeasurementListener listener) {
            listener.onMeasurement(this);
        }
    }

    record MeasurementCodec() implements Codec<Measurement> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Measurement value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Measurement decode(final @NotNull PacketBuffer buffer) {
            return new Measurement(buffer.readVarInt(), buffer.readByteArray(MAX_PAYLOAD_BYTES));
        }
    }

    static final class CountingListener implements MeasurementListener {

        private long received;

        @Override
        public void onMeasurement(final @NotNull Measurement packet) {
            deliveredThroughConnex = packet;
            this.received++;
        }
    }

    // Nothing on the bare-Netty side reaches a type this framework declares. The record below holds
    // the same two fields the framework's packet holds and lays out identically, so the two sides
    // allocate the same object for the same bytes - it is a separate type only so that the bare side
    // implements no interface of this framework's and calls none of its methods.
    record BareMeasurement(int value, byte @NotNull [] payload) {
    }

    static final class BareViolation extends RuntimeException {

        BareViolation(final @NotNull String message) {
            super(message);
        }
    }

    /**
     * The framing layer a competent Netty user writes for this wire format, with nothing left out.
     *
     * <p>Same base class as this framework's own decoder, so the cumulation buffer and its growth
     * behavior are the same rather than merely similar; same three refusals, in the same order,
     * before the payload is waited for; same retained slice downstream, and the same shared empty
     * buffer for a frame that declares no payload.
     */
    static final class BareFrameDecoder extends ByteToMessageDecoder {

        private final int maxFrameLength;

        private boolean refused;

        BareFrameDecoder(final int maxFrameLength) {
            if (maxFrameLength <= 0) {
                throw new IllegalArgumentException("A frame limit is the bound on what a connection "
                        + "will hold for one frame and must be greater than zero, but was "
                        + maxFrameLength + ".");
            }
            this.maxFrameLength = maxFrameLength;
        }

        @Override
        protected void decode(final @NotNull ChannelHandlerContext ctx,
                              final @NotNull ByteBuf in,
                              final @NotNull List<Object> out) {
            if (this.refused) {
                in.skipBytes(in.readableBytes());
                return;
            }

            final int start = in.readerIndex();
            final int length;
            try {
                length = readVarIntIfComplete(in);
            } catch (final BareViolation violation) {
                refuse(ctx, in, violation);
                return;
            }

            if (length == VAR_INT_INCOMPLETE) {
                return;
            }

            // Before the payload is waited for and before anything is held on the strength of it.
            if (length > this.maxFrameLength) {
                refuse(ctx, in, new BareViolation("The peer declared a frame of " + length
                        + " bytes, and this connection accepts " + this.maxFrameLength + " at most."));
                return;
            }

            if (in.readableBytes() < length) {
                in.readerIndex(start);
                return;
            }

            // The length == 0 branch is unchecked by anything in this class: no probe below builds a
            // frame declaring zero bytes, because no packet this protocol carries can ever decode
            // from an empty body, so a zero-length frame can only ever be refused downstream and the
            // Outcome it produces would be indistinguishable from any other refusal. The branch is
            // real and matches the framework's own shared-empty-buffer delivery, but its distinguishing
            // effect - avoiding an allocation - is not something a delivered/refused/packet tuple can
            // observe, so it is stated here as unchecked rather than covered by a probe that could not
            // actually tell it apart from the alternative.
            out.add(length == 0 ? Unpooled.EMPTY_BUFFER : in.readRetainedSlice(length));
        }

        private void refuse(final @NotNull ChannelHandlerContext ctx,
                            final @NotNull ByteBuf in,
                            final @NotNull BareViolation violation) {
            this.refused = true;
            in.skipBytes(in.readableBytes());
            ctx.channel().config().setAutoRead(false);
            ctx.fireExceptionCaught(violation);
            ctx.close();
        }
    }

    /**
     * The dispatch a competent Netty user writes above that framing layer, with nothing left out.
     *
     * <p>The id is read as the same variable-length integer under the same rules; an id this
     * pipeline does not know ends the connection rather than being ignored; the length-bearing field
     * is compared against its maximum before the array behind it exists; and the frame has to be
     * empty when the decode returns.
     */
    static final class BareDispatcher extends ChannelInboundHandlerAdapter {

        private long received;

        private boolean refused;

        @Override
        public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object message) {
            if (!(message instanceof final ByteBuf frame)) {
                ctx.fireChannelRead(message);
                return;
            }
            try {
                if (!this.refused) {
                    dispatch(ctx, frame);
                }
            } finally {
                frame.release();
            }
        }

        private void dispatch(final @NotNull ChannelHandlerContext ctx, final @NotNull ByteBuf frame) {
            try {
                final int packetId = readVarInt(frame);
                if (packetId != PACKET_ID) {
                    throw new BareViolation("Packet id " + packetId + " is registered in neither this "
                            + "phase nor this direction, and this phase closes on a packet it does "
                            + "not expect.");
                }
                final BareMeasurement packet = decode(frame);
                final int trailing = frame.readableBytes();
                if (trailing > 0) {
                    throw new BareViolation("The decode of packet id " + packetId + " left " + trailing
                            + " byte(s) unread at the end of the frame.");
                }
                deliveredThroughBareNetty = packet;
                this.received++;
            } catch (final Throwable failure) {
                end(ctx, failure);
            }
        }

        private static @NotNull BareMeasurement decode(final @NotNull ByteBuf frame) {
            final int value = readVarInt(frame);
            final int length = readVarInt(frame);
            // Both checks stand before the allocation. The idiomatic spelling of this field reads the
            // length and hands it straight to new byte[], which works on well-formed input and hands
            // a peer the size of this connection's next allocation.
            if (length > MAX_PAYLOAD_BYTES) {
                throw new BareViolation("The peer declared a byte array of " + length
                        + " bytes, and this read accepts " + MAX_PAYLOAD_BYTES + " at most.");
            }
            // This explicit guard and the IndexOutOfBoundsException readBytes would raise without it
            // are refused the same way once dispatch()'s catch (Throwable) turns either into the same
            // BareViolation-shaped refusal, so "a payload shorter than it declared" below cannot tell
            // the two spellings apart by outcome - it is satisfied by either one. What this guard
            // actually buys is not a different outcome but skipping the allocation and the copy that
            // readBytes would otherwise start before failing.
            if (frame.readableBytes() < length) {
                throw new BareViolation("A byte array of " + length + " bytes needs more than the "
                        + frame.readableBytes() + " this frame still holds.");
            }
            final byte[] payload = new byte[length];
            frame.readBytes(payload);
            return new BareMeasurement(value, payload);
        }

        private void end(final @NotNull ChannelHandlerContext ctx, final @NotNull Throwable cause) {
            this.refused = true;
            ctx.channel().config().setAutoRead(false);
            ctx.fireExceptionCaught(cause);
            ctx.close();
        }
    }

    // What one pipeline answered for one probe, in the four terms both sides can be compared on: how
    // many packets it delivered, whether the connection survived, whether a refusal reached the
    // pipeline, and what the delivered packet was.
    private record Outcome(long delivered, boolean stillOpen, boolean refused, @NotNull String packet) {
    }

    private record Probe(@NotNull String what, byte @NotNull [] bytes, @NotNull Outcome expected) {
    }

    // floor and ceiling are what the gate enforces; recorded is what the machine this package's
    // documentation names actually read, kept beside them so that a failure can say how far the run
    // moved rather than only that it left the range.
    private record Budget(double floor, double ceiling, double recorded) {
    }
}
