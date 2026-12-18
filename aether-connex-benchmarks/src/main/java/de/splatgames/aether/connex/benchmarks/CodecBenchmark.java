package de.splatgames.aether.connex.benchmarks;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.Codecs;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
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
 * What one decode through a {@code Codec} allocates, measured under warmup and gated on.
 *
 * <p>Allocation per operation is the figure this module gates on, and wall clock is the figure it
 * only ever prints. A two percent timing gate on a shared machine fires on scheduling noise;
 * {@code gc.alloc.rate.norm} moves when an object was added to a path and stays where it was when
 * nothing changed, so a move in it is a change in the code rather than a change in the weather.
 * Nothing in {@link #main(String[])} reads a time, a rate or a percentile.
 *
 * <h2>Running it</h2>
 *
 * <p>Nothing here runs during {@code mvn verify}: this module is compiled on every build and
 * measured on demand. The gate is entered through {@code main}, the way the drivers beside it are,
 * and it fails by throwing rather than by printing:
 *
 * <pre>{@code
 * mvn -pl aether-connex-benchmarks -am -DskipTests compile
 * mvn -pl aether-connex-benchmarks dependency:build-classpath -Dmdep.outputFile=cp.txt
 * java -cp aether-connex-benchmarks/target/classes:$(cat aether-connex-benchmarks/cp.txt) \
 *      de.splatgames.aether.connex.benchmarks.CodecBenchmark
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
 * <h2>What is measured</h2>
 *
 * <p>Three shapes, each a decode a user writes rather than one this framework's own packet path
 * takes: a {@code VarInt} through the primitive codec, a length-bounded string, and a two-field
 * record composed out of both. The framework's own dispatch reads a buffer directly and never
 * through a codec, precisely because a {@code Codec} over a primitive has to box; that boxing is
 * one of the three costs measured here, and it is a cost a user chooses when they choose
 * composition.
 *
 * {@snippet lang=java :
 * // The composed shape the third benchmark decodes, built exactly as a user would build it.
 * Codec<Integer> id = CodecCombinators.declaring(Codecs.VAR_INT, 1);
 * Codec<String> text = CodecCombinators.declaring(Codecs.string(64), 1);
 * Codec<CodecBenchmark.Greeting> greeting = CodecCombinators.record2(
 *         id, CodecBenchmark.Greeting::id,
 *         text, CodecBenchmark.Greeting::text,
 *         CodecBenchmark.Greeting::new);
 * }
 *
 * <h2>What the figures do not establish</h2>
 *
 * <p>{@code gc.alloc.rate.norm} is a whole-JVM allocation counter divided by the operation count of
 * the iteration, not the benchmark thread's own allocation, so the harness's own threads are in
 * every reading. The floor of that noise is around a millionth of a byte an operation and the
 * budgets below are whole bytes, so it does not reach them - but it does mean these numbers may not
 * be compared against a per-thread figure taken anywhere else in this repository.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
@State(Scope.Benchmark)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.NANOSECONDS)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
// The fork is told the leak detection level rather than left to inherit one. A forked JVM started
// out of a Surefire run would otherwise carry PARANOID, whose trace records cost about 2208 bytes a
// read - two orders of magnitude above every budget in this class, and a figure about the detector
// rather than about a decode.
@Fork(value = 1, jvmArgsAppend = {"-Dio.netty.leakDetection.level=disabled"})
public class CodecBenchmark {

    /**
     * The largest string any benchmark here will decode, in bytes.
     *
     * <p>A codec over a length-bearing value has no spelling without a maximum, so this is a
     * required argument rather than a tuning knob.
     */
    public static final int MAX_STRING_BYTES = 64;

    private static final Logger LOG = Logger.getLogger(CodecBenchmark.class.getName());

    private static final String ALLOCATION_PER_OPERATION = "gc.alloc.rate.norm";

    private static final int VAR_INT_ABOVE_THE_INTEGER_CACHE = 300;

    private static final String TEXT = "connex-benchmark";

    /**
     * The budget each benchmark's allocation per operation has to land inside.
     *
     * <p>Read on the reference machine this package's documentation names, one fork, five warmup
     * and five measurement iterations of one second, with no JVM flags beyond the leak detector line
     * above. Every budget is two-sided on purpose: a ceiling alone is passed by a benchmark whose
     * body was emptied, because a decode that decodes nothing allocates nothing.
     *
     * <ul>
     *   <li>{@code decodeVarInt} read 16 bytes an operation, which is one boxed {@code Integer} and
     *       nothing else. The value decoded sits above the range {@code Integer.valueOf} caches, so
     *       the box is genuinely allocated; a value inside that range would allocate nothing here
     *       and a floor would then be the wrong shape of assertion entirely.</li>
     *   <li>{@code decodeBoundedString} read 288 bytes an operation for a sixteen-byte string. The
     *       string and the array behind it are a small part of that: a UTF-8 read allocates a fresh
     *       {@code CharsetDecoder} per call, which the buffer's own documentation names as a cost
     *       and which brings its own intermediate buffers, and the bytes are decoded into a
     *       {@code CharBuffer} before being copied once more into the returned string. This is that
     *       sentence turned into a number.</li>
     *   <li>{@code decodeTwoFieldRecord} read 328 bytes an operation, which is the two above plus
     *       the twenty-four byte record that holds them.</li>
     * </ul>
     *
     * <p>The floors sit a little under the smallest object each decode must produce, so that a
     * different object header layout does not turn a passing measurement into a failing one. The
     * ceilings sit eight bytes over the reading - less than one object header on every layout this
     * class has run under - rather than leaving whole objects of headroom: {@code gc.alloc.rate.norm}
     * is object-layout arithmetic over an operation count, not a wall-clock figure, and it read
     * bit-identical across three JVM launches and fifteen iterations in the run this budget was taken
     * from. What moves this metric is a change to the code under measurement or a flag such as
     * {@code -XX:-UseCompressedOops} that changes the object layout itself, and a run under such a
     * flag is a different measurement that is meant to fail here rather than be pre-absorbed into a
     * wide band. What these ceilings exist to notice is one extra boxed value or one extra
     * {@code new Object()} per decode, and a ceiling wider than a header is a ceiling that misses it.
     */
    private static final Map<String, Budget> BUDGETS = Map.of(
            "decodeVarInt", new Budget(12.0d, 24.0d, 16.00d),
            "decodeBoundedString", new Budget(48.0d, 296.0d, 288.00d),
            "decodeTwoFieldRecord", new Budget(72.0d, 336.0d, 328.00d));

    private Codec<String> stringCodec;

    private Codec<Greeting> greetingCodec;

    private ByteBuf varIntBytes;

    private ByteBuf stringBytes;

    private ByteBuf greetingBytes;

    private PacketBuffer varIntBuffer;

    private PacketBuffer stringBuffer;

    private PacketBuffer greetingBuffer;

    /**
     * Creates the state one trial is measured against.
     *
     * <p>JMH constructs this itself, once per trial, through the subclass its processor generates,
     * which is why it is public and why the class is not final. Nothing is built here: the buffers
     * every benchmark reads are encoded in {@link #encodeTheBytesEveryBenchmarkDecodes()}, which
     * JMH calls after construction and before the first measured operation.
     */
    public CodecBenchmark() {
    }

    /**
     * Runs every benchmark this class declares and fails if any of them left its recorded budget.
     *
     * <p>Exits normally when every figure landed inside its budget, and throws otherwise. Three
     * things are checked and none of them is a duration: that JMH found and ran every benchmark
     * this class declares, that each one's allocation per operation is at or above its floor, and
     * that it is at or below its ceiling.
     *
     * @param args ignored; the run is configured here rather than from the command line, because a
     *             gate whose thresholds can be argued away on the command line is not a gate
     * @throws RunnerException       if JMH itself could not complete the run
     * @throws IllegalStateException if a benchmark this class declares did not run, or if one of
     *                               them allocated outside its recorded budget
     */
    public static void main(final String @NotNull [] args) throws RunnerException {
        final Collection<RunResult> results = new Runner(new OptionsBuilder()
                .include(CodecBenchmark.class.getName() + "\\.")
                .addProfiler(GCProfiler.class)
                .shouldFailOnError(true)
                .build())
                .run();

        everyBenchmarkThisClassDeclaresActuallyRan(results);
        allocationPerOperationIsWithinItsRecordedBudget(results);
    }

    /**
     * Encodes, once per trial, the bytes every benchmark below decodes.
     *
     * <p>The fixtures are unpooled heap buffers, which no leak detector level ever wraps, so
     * nothing the detector does is inside any figure this class reports.
     */
    @Setup(Level.Trial)
    public void encodeTheBytesEveryBenchmarkDecodes() {
        this.stringCodec = Codecs.string(MAX_STRING_BYTES);
        this.greetingCodec = CodecCombinators.record2(
                CodecCombinators.declaring(Codecs.VAR_INT, 1), Greeting::id,
                CodecCombinators.declaring(this.stringCodec, 1), Greeting::text,
                Greeting::new);

        this.varIntBytes = Unpooled.buffer(8);
        this.stringBytes = Unpooled.buffer(64);
        this.greetingBytes = Unpooled.buffer(72);
        this.varIntBuffer = PacketBuffer.wrapping(this.varIntBytes);
        this.stringBuffer = PacketBuffer.wrapping(this.stringBytes);
        this.greetingBuffer = PacketBuffer.wrapping(this.greetingBytes);

        Codecs.VAR_INT.encode(this.varIntBuffer, VAR_INT_ABOVE_THE_INTEGER_CACHE);
        this.stringCodec.encode(this.stringBuffer, TEXT);
        this.greetingCodec.encode(this.greetingBuffer,
                new Greeting(VAR_INT_ABOVE_THE_INTEGER_CACHE, TEXT));
    }

    /**
     * Releases the three fixture buffers at the end of the trial.
     */
    @TearDown(Level.Trial)
    public void releaseTheFixtureBuffers() {
        this.varIntBytes.release();
        this.stringBytes.release();
        this.greetingBytes.release();
    }

    /**
     * Decodes one {@code VarInt} through the primitive codec.
     *
     * @return the boxed value, returned so that the box escapes and cannot be scalar-replaced out
     *         of the reading
     */
    @Benchmark
    public @NotNull Integer decodeVarInt() {
        this.varIntBytes.readerIndex(0);
        return Codecs.VAR_INT.decode(this.varIntBuffer);
    }

    /**
     * Decodes one length-bounded string.
     *
     * @return the decoded string, returned so that it escapes the benchmark method
     */
    @Benchmark
    public @NotNull String decodeBoundedString() {
        this.stringBytes.readerIndex(0);
        return this.stringCodec.decode(this.stringBuffer);
    }

    /**
     * Decodes one two-field record composed out of the two codecs above.
     *
     * @return the decoded record, returned so that it escapes the benchmark method
     */
    @Benchmark
    public @NotNull Greeting decodeTwoFieldRecord() {
        this.greetingBytes.readerIndex(0);
        return this.greetingCodec.decode(this.greetingBuffer);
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
                        + "operation, below its floor of " + budget.floor() + ". A decode that "
                        + "produced nothing allocates nothing, so this is the bound that empties "
                        + "out when the body of the decode does.");
            }
            if (perOperation > budget.ceiling()) {
                throw new IllegalStateException(name + " allocated " + perOperation + " bytes an "
                        + "operation, above its ceiling of " + budget.ceiling() + ". The recorded "
                        + "reading is " + budget.recorded() + ", so this is another object per "
                        + "decode rather than measurement noise.");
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

    /**
     * The two-field value the third benchmark decodes.
     *
     * <p>A record over an {@code int} and a {@code String}, which is the smallest shape that has
     * something to say about composition: a decode of it allocates both fields and the record that
     * holds them, and the budget for it is the sum of the other two plus that record.
     *
     * {@snippet lang=java :
     * CodecBenchmark.Greeting greeting = new CodecBenchmark.Greeting(300, "connex-benchmark");
     * }
     *
     * @param id   the numeric field, decoded as a {@code VarInt}
     * @param text the textual field, decoded as a length-bounded string
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public record Greeting(int id, @NotNull String text) {
    }

    // floor and ceiling are what the gate enforces; recorded is what the machine named in BUDGETS
    // actually read, kept beside them so that a failure can say how far the run moved rather than
    // only that it left the range.
    private record Budget(double floor, double ceiling, double recorded) {
    }
}
