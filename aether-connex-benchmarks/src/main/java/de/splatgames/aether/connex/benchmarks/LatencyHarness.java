package de.splatgames.aether.connex.benchmarks;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.HdrHistogram.Histogram;
import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.logging.Logger;

/**
 * Round trip latency over a real socket, measured at a constant target rate and recorded against the
 * time each request was <em>due</em> rather than the time it actually left.
 *
 * <p>A load generator that waits for a reply before sending the next request measures its own
 * patience: when the system under test stalls, such a generator stops sending, so the stall costs it
 * a handful of samples instead of the thousands of late requests a real client would have piled up.
 * That is coordinated omission, and it makes a system look best exactly where it behaves worst. This
 * harness is open loop - it sends on a fixed cadence and never waits for a reply to schedule the
 * next request - and every sample is {@code completion - intended}, where the intended time is
 * {@code start + sequence * interval} and comes from the schedule alone.
 *
 * <h2>Why the library's own correction is not used</h2>
 *
 * <p>HdrHistogram offers {@code recordValueWithExpectedInterval} and
 * {@code copyCorrectedForCoordinatedOmission}, both of which name the problem in their own
 * documentation and neither of which is used here. They are statistical back-fill: given one
 * observation larger than the expected interval, they synthesize the samples a closed-loop generator
 * would have missed. This harness has nothing to synthesize, because it did not miss them - a
 * request delayed by the harness's own backlog is still measured from the moment it was due, so the
 * delay is already inside that request's own figure. Anyone tempted to "fix" this class by reaching
 * for either method would be replacing a measurement with an estimate of one.
 *
 * <h2>Holding the cadence, and admitting when it was not held</h2>
 *
 * <p>The generator spins against {@link System#nanoTime()} rather than parking. Parking overshoots
 * by an amount that is roughly constant regardless of the interval asked for, so it cannot hold a
 * cadence whose interval is near or below that constant - the wait itself becomes the dominant term.
 * Spinning is far tighter but not perfect: the thread can still be preempted, and an occasional
 * large miss is a property of the machine rather than a defect here.
 *
 * <p>So the harness measures its own fidelity and reports it, and the verdict reads that measurement
 * rather than the throughput. A generator preempted in the middle of a schedule catches up
 * afterwards - an overdue request waits for nothing, so the sends go back to back until the schedule
 * is caught - and finishes the window at very nearly the rate it was asked for. Throughput over the
 * whole window therefore cannot see the miss at all. What can see it is the pair of figures the
 * generator keeps about itself: how many sends it reached only after the next request was already
 * due, and the worst lag any one send accumulated. {@link Report#heldItsRate()} reads both of those
 * and the achieved rate, and {@link #main(String[])} refuses a run that fails any of the three.
 * None of that is a judgment about the system under test: every one of those figures is a fact
 * about the schedule, and no latency this harness measured is compared against anything.
 *
 * <h2>What is checked while a run is in flight</h2>
 *
 * <p>The generator thread is not the connection's event loop, and
 * {@link de.splatgames.aether.connex.api.connection.Connection#send(de.splatgames.aether.connex.api.packet.Packet)}
 * called from such a thread closes the connection on a registration mistake instead of throwing.
 * A harness that kept recording after that would report percentiles about a connection that was no
 * longer there, so a connection that ends before the last reply arrives fails the run out loud.
 *
 * <p>An open loop generator can also out-run the pipeline it is driving. {@code send} from another
 * thread only enqueues, and the queue it enqueues onto has no bound of its own, so a rate the
 * pipeline cannot drain turns into a growing backlog that is charged to every sample as latency -
 * the harness measuring its own queue and publishing the figure under the system's name. The
 * requests in flight are therefore counted and bounded, and a run that exceeds the bound is refused
 * as a rate this pipeline cannot drain rather than allowed to report it as latency.
 *
 * <h2>Running it</h2>
 *
 * <p>Nothing here runs during {@code mvn verify}: this module is compiled on every build and
 * measured on demand, the way the benchmarks and drivers beside it are. The entry point checks
 * itself first and fails by throwing rather than by printing:
 *
 * <pre>{@code
 * mvn -B -ntp -pl aether-connex-benchmarks -am -DskipTests compile
 * mvn -B -ntp -pl aether-connex-benchmarks dependency:build-classpath -Dmdep.outputFile=target/cp.txt
 * java -cp aether-connex-benchmarks/target/classes:$(cat aether-connex-benchmarks/target/cp.txt) \
 *      de.splatgames.aether.connex.benchmarks.LatencyHarness [requestsPerSecond] [requests]
 * }</pre>
 *
 * <p>All three lines run from the repository root as they stand, and the classpath file lands under
 * {@code target} so that a measurement run leaves nothing behind for someone to commit by accident.
 * No figure this harness produces is written down anywhere in this repository: a latency reading
 * belongs to the machine that took it, and a number copied into a file is a number nobody re-runs.
 * Run it for a current reading.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An instance is not shared. {@link #run()} occupies the calling thread for the whole schedule -
 * that thread is the load generator - while replies are recorded on the connection's own event loop,
 * and the two meet exactly once, when the last reply releases the latch {@code run} is waiting on.
 * A second concurrent {@code run} on the same instance is not supported and is not needed: an
 * instance holds only its schedule, so a second run is a second instance.
 *
 * {@snippet lang=java :
 * // Twenty thousand requests a second for one second, over a loopback connection this harness owns.
 * LatencyHarness harness = new LatencyHarness(20_000, 20_000);
 * LatencyHarness.Report report = harness.run();
 * if (!report.heldItsRate()) {
 *     throw new IllegalStateException("The load generator fell behind: " + report.describe());
 * }
 * System.getLogger("latency").log(System.Logger.Level.INFO, report.describe());
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.Connex
 * @since 0.1.0
 */
public final class LatencyHarness {

    // A logger rather than System.out: printing to a standard stream is refused everywhere outside
    // the examples module, and the destination stays the operator's to redirect.
    private static final Logger LOG = Logger.getLogger(LatencyHarness.class.getName());

    private static final PhaseId ECHO = PhaseId.of("echo");

    private static final int REQUEST_ID = 0x00;

    private static final int REPLY_ID = 0x00;

    // One packet id and one long, so a frame is a handful of bytes and the socket is never the
    // subject of the measurement.
    private static final int MAX_FRAME_LENGTH = 64;

    private static final int SIGNIFICANT_DIGITS = 3;

    private static final long NANOS_A_SECOND = TimeUnit.SECONDS.toNanos(1);

    private static final int REPLY_TIMEOUT_SECONDS = 10;

    private static final long REPLY_POLL_MILLIS = 10L;

    // A run that achieved less than this fraction of the cadence it scheduled is labeled with a
    // rate it was not taken at, and the label is what a reader takes away from a percentile.
    private static final double MINIMUM_HELD_RATE_FRACTION = 0.99d;

    // The two bounds below are what the verdict reads instead of the throughput, and they are
    // chosen from readings rather than from taste. Eleven runs of the default schedule on an idle
    // twenty-core development machine counted 71 to 155 late sends of 20000 (0.36% to 0.78%) with a
    // worst lag of 159 to 388 microseconds. The same schedule with 24 spinning background processes
    // counted 8055 and 9635 late sends (40% and 48%) with a worst lag of 21.2 and 32.5 milliseconds,
    // while finishing the window at 19999 and 20001 a second - which is why the throughput alone
    // accepts it. Two percent of the sends and two milliseconds sit between the two shapes with room
    // on both sides: two and a half times the worst idle reading, twenty times below the loaded one.
    private static final double MOST_LATE_SENDS_FRACTION = 0.02d;

    private static final long WORST_TOLERATED_SEND_LAG_NANOS = TimeUnit.MILLISECONDS.toNanos(2);

    // An open loop generator whose pipeline cannot keep up piles requests onto an unbounded queue,
    // and every nanosecond they spend there is charged to a sample. The default schedule's mean
    // round trip on this machine is tens of microseconds, which is one or two requests in flight; a
    // run struggling badly enough to matter still sits in the low hundreds. Ten thousand is far
    // above anything a run worth reading produces and low enough that the backlog stays a bounded
    // few megabytes rather than an OutOfMemoryError.
    private static final long MOST_REQUESTS_IN_FLIGHT = 10_000L;

    private static final int HIGHEST_REQUESTS_PER_SECOND = 1_000_000_000;

    // Two requests is one interval, and an interval is the shortest window a rate can be measured
    // over. One request has no window at all.
    private static final int LEAST_REQUESTS = 2;

    private static final int DEFAULT_REQUESTS_PER_SECOND = 20_000;

    private static final int DEFAULT_REQUESTS = 20_000;

    private static final int REQUESTS_THE_STALLED_CHECKS_SEND = 10;

    private static final int THE_STALLED_CHECKS_REQUESTS_PER_SECOND = 1_000;

    // Twice the cadence the stalled checks ask for, so the generator falls one whole interval
    // further behind on every single request rather than on whichever ones the machine felt like.
    private static final long THE_STALLED_CHECKS_STALL_NANOS = TimeUnit.MILLISECONDS.toNanos(2);

    // A schedule long enough for the three percentiles this harness reports to fall in three
    // different places, so a report that took them all from one percentile cannot pass.
    private static final int THE_REPORT_CHECKS_SAMPLES = 1_000_000;

    private static final long THE_RECORDER_CHECKS_GAP_NANOS = TimeUnit.MILLISECONDS.toNanos(5);

    private static final long THE_RECORDER_CHECKS_SLACK_NANOS = TimeUnit.SECONDS.toNanos(1);

    private static final double NANOS_A_MICROSECOND = 1_000.0d;

    private final int requestsPerSecond;

    private final int requests;

    private final long intervalNanos;

    /**
     * Builds a harness that will send this many requests at this rate.
     *
     * <p>The cadence is {@code 1_000_000_000 / requestsPerSecond} nanoseconds, truncated, and the
     * whole schedule is fixed here: request {@code n} is due at {@code start + n * interval} and at
     * no other time, whatever the requests before it did. Truncation means the cadence can be
     * quicker than the rate that was asked for - at rates above a hundred million a second, much
     * quicker - so the report carries the interval and the rate that interval actually schedules,
     * and the verdict is taken against the schedule rather than against the label.
     *
     * @param requestsPerSecond how many requests a second the generator sends, from {@code 1}
     *                          through {@code 1000000000}, which is one request a nanosecond and the
     *                          point below which the cadence would truncate to zero
     * @param requests          how many requests the schedule holds, at least {@code 2}, since one
     *                          request spans no interval and a rate over no window means nothing
     * @throws IllegalArgumentException if the rate is outside that range, or if the request count is
     *                                  smaller than two
     */
    public LatencyHarness(final int requestsPerSecond, final int requests) {
        if (requestsPerSecond < 1 || requestsPerSecond > HIGHEST_REQUESTS_PER_SECOND) {
            throw new IllegalArgumentException("A target rate has to be between 1 and "
                    + HIGHEST_REQUESTS_PER_SECOND + " requests a second, not " + requestsPerSecond
                    + ". Above that the cadence truncates to zero nanoseconds and there is no "
                    + "schedule left to hold.");
        }
        if (requests < LEAST_REQUESTS) {
            throw new IllegalArgumentException("A schedule holds at least " + LEAST_REQUESTS
                    + " requests, not " + requests + ". The rate a run achieved is its requests "
                    + "over the window they span, and " + LEAST_REQUESTS + " requests span one "
                    + "interval - fewer span no window at all, so there is no rate to report and "
                    + "nothing for the verdict to read.");
        }
        this.requestsPerSecond = requestsPerSecond;
        this.requests = requests;
        this.intervalNanos = NANOS_A_SECOND / requestsPerSecond;
    }

    /**
     * Runs the whole schedule against a loopback connection this call opens and closes, and answers
     * with what it measured.
     *
     * <p>The calling thread is the load generator for the length of the schedule: it spins to each
     * request's due time, sends, and moves on without waiting for anything to come back. Replies are
     * recorded on the connection's own event loop, each against the time its request was due, and
     * this call returns once the last one has arrived.
     *
     * <p>A returned report is not a passed run. It says what rate was achieved, how often the
     * generator was late and how far it ever lagged, and {@link Report#heldItsRate()} is what turns
     * that into a verdict.
     *
     * @return what the run measured, including how well the cadence itself was held
     * @throws IOException           if the loopback server could not be bound or the client could
     *                               not reach it
     * @throws InterruptedException  if the calling thread was interrupted while waiting for the
     *                               replies
     * @throws IllegalStateException if the generator out-ran what the pipeline could drain, if the
     *                               connection ended before the last reply arrived, if the replies
     *                               stopped coming while it was still open, or if a reply could not
     *                               be recorded - in every case the figures would be about a
     *                               conversation that was not the one the report claims
     */
    public @NotNull Report run() throws IOException, InterruptedException {
        final Histogram latencies = autoResizingHistogram();
        final CountDownLatch replies = new CountDownLatch(this.requests);
        final Recorder recorder = new Recorder(latencies, replies);
        final Protocol protocol = protocol();
        try (Connex.Server server = Connex.server(protocol, ephemeral(), MAX_FRAME_LENGTH,
                (phase, connection) -> new Responder(connection))) {
            final Connection client = Connex.client(protocol, server.localAddress(), MAX_FRAME_LENGTH,
                    (phase, connection) -> recorder);
            final AtomicBoolean ended = new AtomicBoolean();
            // Sets a flag and nothing else: this runs on the connection's event loop, where the
            // contract on Connection#onClose forbids blocking and where anything proportional to
            // the request count would hold the loop for the length of the schedule.
            client.onClose(closed -> ended.set(true));
            try {
                final Cadence cadence =
                        sendOnSchedule(client, () -> this.requests - replies.getCount());
                final boolean everyReplyArrived = awaitTheReplies(replies, ended);
                refuseARunWhoseConnectionEndedUnderneathIt(ended.get());
                refuseARunThatNeverHeardBackFromItsPeer(everyReplyArrived, replies.getCount());
                refuseARunWhoseSamplesCouldNotAllBeRecorded(recorder);
                return reportOf(cadence, latencies);
            } finally {
                client.close();
            }
        }
    }

    /**
     * Checks itself, measures, prints one line and refuses a run that could not hold its cadence.
     *
     * <p>Everything below is established before a figure is printed, and each of them fails by
     * throwing. That a report takes each percentile from the percentile it names and puts every
     * figure it carries on the line it prints. That the verdict refuses a generator which fell
     * behind and then caught up, which is the shape throughput alone cannot see. That a schedule too
     * short to have a rate is refused, and that a rate the pipeline cannot drain is refused as such.
     * That the responder hands a request's own due time back and the recorder records the gap
     * between that due time and the reply's arrival, neither of which the socket run would notice if
     * they were wrong. That the schedule advances by its own interval however late the sends went,
     * and that a request carries the time it was due rather than the time it left. Those last two
     * and the late-send count run against a connection that stalls on every send, so they force the
     * intended and actual times apart by construction rather than waiting for a machine to do it.
     * The measured run that follows is warmed once and discarded, because the first run of anything
     * pays for class loading, a cold JIT and a cold socket.
     *
     * @param args the target rate and the request count, in that order, both optional
     * @throws IOException           if a loopback connection could not be opened
     * @throws InterruptedException  if the run was interrupted while waiting for replies
     * @throws IllegalStateException if one of the self-checks failed, or if the measured run did not
     *                               hold the schedule it was asked for
     */
    public static void main(final String @NotNull [] args) throws IOException, InterruptedException {
        final int requestsPerSecond =
                args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_REQUESTS_PER_SECOND;
        final int requests = args.length > 1 ? Integer.parseInt(args[1]) : DEFAULT_REQUESTS;

        aReportTakesEachPercentileFromThePercentileItNames();
        aVerdictReadsTheLateSendsAndTheWorstLagRatherThanTheThroughputAlone();
        aScheduleTooShortToHaveARateIsRefused();
        aBacklogTheHarnessCannotDrainIsRefusedAsARateRatherThanReportedAsLatency();
        aResponderHandsBackTheDueTimeItWasGiven();
        aRecorderRecordsTheGapBetweenADueTimeAndTheReplyThatCarriesItBack();

        final LatencyHarness stalled = new LatencyHarness(THE_STALLED_CHECKS_REQUESTS_PER_SECOND,
                REQUESTS_THE_STALLED_CHECKS_SEND);
        final StallingConnection peer = new StallingConnection(THE_STALLED_CHECKS_STALL_NANOS,
                REQUESTS_THE_STALLED_CHECKS_SEND);
        final Cadence cadence = stalled.sendOnSchedule(peer, peer::sends);
        aScheduleAdvancesByItsOwnIntervalHoweverLateTheSendsActuallyWent(stalled, peer);
        aRequestCarriesTheTimeItWasDueRatherThanTheTimeItWasSent(peer);
        aGeneratorThatCannotKeepUpCountsEverySendItWasLateForAndRefusesTheRate(stalled, cadence);

        // Run once and thrown away: the first schedule of a JVM pays for class loading, a cold JIT
        // and a cold socket, none of which the figures below are about.
        new LatencyHarness(requestsPerSecond, requests).run();
        final Report report = new LatencyHarness(requestsPerSecond, requests).run();
        aRunNeverClaimsToHaveSentFasterThanItsOwnScheduleAllowed(report);
        LOG.info(report::describe);
        refuseARunThatDidNotHoldTheScheduleItWasAskedFor(report);
    }

    // The generator loop. Every intended time is computed from the schedule and never from when a
    // send actually happened, so a send the loop reached late does not push the ones after it back:
    // the schedule is what the figures are measured against, and it does not move.
    private @NotNull Cadence sendOnSchedule(final @NotNull Connection connection,
                                            final @NotNull LongSupplier repliesReceived) {
        final long start = System.nanoTime();
        long worstLagNanos = 0L;
        long lateSends = 0L;
        long lastSendAt = start;
        for (long sequence = 0L; sequence < this.requests; sequence++) {
            final long intendedAt = start + sequence * this.intervalNanos;
            long now = System.nanoTime();
            while (now - intendedAt < 0L) {
                Thread.onSpinWait();
                now = System.nanoTime();
            }
            final long lagNanos = now - intendedAt;
            if (lagNanos >= this.intervalNanos) {
                lateSends++;
            }
            worstLagNanos = Math.max(worstLagNanos, lagNanos);
            connection.send(new Request(intendedAt));
            lastSendAt = System.nanoTime();
            refuseARateThePipelineCannotDrain(sequence + 1L - repliesReceived.getAsLong(),
                    this.requestsPerSecond);
        }
        // The window a rate is measured over is the one the schedule spans: the requests sit at both
        // of its ends, so it holds one interval fewer than it holds requests. Dividing the whole
        // count by it would report every healthy run as faster than the rate it was asked for.
        final long sendWindowNanos = Math.max(1L, lastSendAt - start);
        return new Cadence(lateSends, worstLagNanos,
                (this.requests - 1L) * (double) NANOS_A_SECOND / sendWindowNanos);
    }

    private static boolean awaitTheReplies(final @NotNull CountDownLatch replies,
                                           final @NotNull AtomicBoolean ended)
            throws InterruptedException {
        // Polled rather than woken by the close listener, because waking it from there would mean
        // counting a latch down once per outstanding reply on the event loop. This thread is the
        // generator and has nothing left to do, so a poll costs nothing that matters.
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(REPLY_TIMEOUT_SECONDS);
        boolean everyReplyArrived = replies.await(REPLY_POLL_MILLIS, TimeUnit.MILLISECONDS);
        while (!everyReplyArrived && !ended.get() && System.nanoTime() - deadline < 0L) {
            everyReplyArrived = replies.await(REPLY_POLL_MILLIS, TimeUnit.MILLISECONDS);
        }
        return everyReplyArrived;
    }

    private static void refuseARateThePipelineCannotDrain(final long inFlight,
                                                          final int requestsPerSecond) {
        if (inFlight > MOST_REQUESTS_IN_FLIGHT) {
            throw new IllegalStateException(inFlight + " requests are in flight at "
                    + requestsPerSecond + " requests a second, which is more than the "
                    + MOST_REQUESTS_IN_FLIGHT + " this harness allows. A send from the generator "
                    + "thread only enqueues, onto a queue with no bound of its own, so a rate the "
                    + "pipeline cannot drain becomes a backlog rather than a refusal - and every "
                    + "nanosecond a request spends in that backlog is charged to its own sample. "
                    + "The figures such a run would print are the harness measuring its own queue "
                    + "under the system's name. Ask for a rate this pipeline can drain.");
        }
    }

    private static void refuseARunWhoseConnectionEndedUnderneathIt(final boolean ended) {
        if (ended) {
            throw new IllegalStateException("The connection ended before the last reply arrived, so "
                    + "every figure this run would report is about a conversation that was no longer "
                    + "happening. The load generator is not the connection's event loop, and a send "
                    + "made from such a thread closes the connection instead of throwing when the "
                    + "packet is not registered for the phase and direction in force; a recording "
                    + "listener that throws closes it too. Neither leaves anything for a harness to "
                    + "notice on its own, which is why this is checked rather than assumed.");
        }
    }

    private static void refuseARunThatNeverHeardBackFromItsPeer(final boolean everyReplyArrived,
                                                                final long missing) {
        if (!everyReplyArrived) {
            throw new IllegalStateException(missing + " replies never arrived within "
                    + REPLY_TIMEOUT_SECONDS + " seconds of the schedule finishing, on a connection "
                    + "that was still open. A percentile taken over the replies that did arrive is a "
                    + "percentile over the fast half of the run, which is the shape of report this "
                    + "harness exists to avoid producing.");
        }
    }

    private static void refuseARunWhoseSamplesCouldNotAllBeRecorded(
            final @NotNull Recorder recorder) {
        final long early = recorder.repliesThatArrivedBeforeTheirRequestWasDue();
        if (early > 0L) {
            throw new IllegalStateException(early + " replies arrived before the request they answer "
                    + "was due, which is a difference no schedule can produce: the generator waits "
                    + "for a request's due time before it sends. The clock the schedule and the "
                    + "recorder read moved between them, and a run whose samples are that far apart "
                    + "from their own schedule is not a measurement of anything.");
        }
        final long refused = recorder.samplesTheHistogramRefused();
        if (refused > 0L) {
            throw new IllegalStateException(refused + " samples were larger than the histogram could "
                    + "hold and were left out of it. Every percentile below would be taken over the "
                    + "samples that fit, which is a distribution with its own tail removed.");
        }
    }

    private static void refuseARunThatDidNotHoldTheScheduleItWasAskedFor(
            final @NotNull Report report) {
        if (!report.heldItsRate()) {
            throw new IllegalStateException("The load generator scheduled "
                    + Math.round(report.scheduledRequestsPerSecond()) + " requests a second, "
                    + "achieved " + Math.round(report.achievedRequestsPerSecond()) + ", was late for "
                    + report.lateSends() + " of " + report.requests() + " sends and lagged as far as "
                    + report.worstSendLagNanos() + " nanoseconds behind. The figures it took are "
                    + "labeled with a rate they were not taken at, and a percentile is read against "
                    + "its label. A generator preempted in the middle of a schedule catches up "
                    + "afterwards and finishes the window on time, so the late sends and the worst "
                    + "lag are what say it happened at all. These are facts about the harness's own "
                    + "schedule rather than a threshold on any latency it measured. Ask for a rate "
                    + "this machine can hold, or run the generator somewhere it is not competing "
                    + "for a core. The run read " + report.describe());
        }
    }

    // Tiers sized so that each percentile this harness reports falls inside a different one: with a
    // million samples, p99.9 lands in the 1500 samples above rank 998000, p99.99 in the 400 above
    // 999500, p99.999 in the 19 above 999980, and the single largest sample is the maximum. A report
    // that took two of its figures from one percentile puts the same value in two tiers, and a
    // report that took them all from the median reports 1000 nanoseconds throughout.
    private static void aReportTakesEachPercentileFromThePercentileItNames() {
        final Histogram latencies = autoResizingHistogram();
        record Tier(long valueNanos, int samples) {
        }
        final List<Tier> tiers = List.of(new Tier(1_000L, 998_000), new Tier(2_000_000L, 1_500),
                new Tier(3_000_000L, 400), new Tier(4_000_000L, 80), new Tier(5_000_000L, 19),
                new Tier(6_000_000L, 1));
        long sumNanos = 0L;
        int samples = 0;
        for (final Tier tier : tiers) {
            for (int sample = 0; sample < tier.samples(); sample++) {
                latencies.recordValue(tier.valueNanos());
            }
            sumNanos += tier.valueNanos() * tier.samples();
            samples += tier.samples();
        }
        if (samples != THE_REPORT_CHECKS_SAMPLES) {
            throw new IllegalStateException("The tiers hold " + samples + " samples where the ranks "
                    + "they were sized against assume " + THE_REPORT_CHECKS_SAMPLES + ".");
        }
        final LatencyHarness harness = new LatencyHarness(DEFAULT_REQUESTS_PER_SECOND, samples);
        final Report report = harness.reportOf(new Cadence(0L, 0L, DEFAULT_REQUESTS_PER_SECOND),
                latencies);
        aFigureIsTheOneItWasTakenFrom("the mean", report.meanNanos(),
                sumNanos / (double) samples);
        aFigureIsTheOneItWasTakenFrom("p99.9", report.p999Nanos(), 2_000_000.0d);
        aFigureIsTheOneItWasTakenFrom("p99.99", report.p9999Nanos(), 3_000_000.0d);
        aFigureIsTheOneItWasTakenFrom("p99.999", report.p99999Nanos(), 5_000_000.0d);
        aFigureIsTheOneItWasTakenFrom("the maximum", report.maxNanos(), 6_000_000.0d);
        aReportedLineNamesEveryFigureTheReportCarries(report);
    }

    // A histogram of three significant digits answers within a thousandth of the value recorded, so
    // anything further out than that came from somewhere else - and the tiers are whole millions
    // apart, so there is no reading between two of them for a tolerance to blur.
    private static void aFigureIsTheOneItWasTakenFrom(final @NotNull String figure,
                                                      final double reported,
                                                      final double recorded) {
        if (Math.abs(reported - recorded) > recorded / 1_000.0d) {
            throw new IllegalStateException("A report gave " + figure + " as " + reported
                    + " nanoseconds over samples in which it is " + recorded + ". A figure has to "
                    + "come from the percentile it is labeled with: a median printed under a "
                    + "p99.9 label reads as a tail that is not there, and nothing downstream of the "
                    + "label can tell the difference.");
        }
    }

    // Every figure the record carries, read back off the line it printed, so that a report which
    // dropped one of them - most easily the mean, which is the one a reader would not miss - fails
    // here rather than quietly narrowing what the harness publishes.
    private static void aReportedLineNamesEveryFigureTheReportCarries(final @NotNull Report report) {
        final String described = report.describe();
        for (final String figure : List.of(
                report.requests() + " requests",
                "at " + report.requestsPerSecond() + " a second",
                report.intervalNanos() + " ns apart",
                microseconds("worst lag", report.worstSendLagNanos()),
                report.lateSends() + " late sends",
                String.format(Locale.ROOT, "mean %.1f us",
                        report.meanNanos() / NANOS_A_MICROSECOND),
                microseconds("p99.9", report.p999Nanos()),
                microseconds("p99.99", report.p9999Nanos()),
                microseconds("p99.999", report.p99999Nanos()),
                microseconds("max", report.maxNanos()))) {
            if (!described.contains(figure)) {
                throw new IllegalStateException("A report has to name " + figure + ", and this one "
                        + "reads \"" + described + "\". Percentiles are reported from p99.9 upward "
                        + "and the mean never stands alone: a mean on its own says nothing about the "
                        + "tail, and a tail without a mean says nothing about the common case.");
            }
        }
    }

    private static @NotNull String microseconds(final @NotNull String figure, final long nanos) {
        return String.format(Locale.ROOT, "%s %.1f us", figure, nanos / NANOS_A_MICROSECOND);
    }

    // The check the throughput cannot make. All three reports below finish their window at exactly
    // the rate they scheduled, because an overdue request waits for nothing and a generator that was
    // preempted sends back to back until it has caught up. What tells them apart is what the
    // generator recorded about itself while it was behind.
    private static void aVerdictReadsTheLateSendsAndTheWorstLagRatherThanTheThroughputAlone() {
        final Report caughtUpAfterHalfTheSendsWereLate = aScheduleThatFinishedOnTime(9_635L,
                TimeUnit.MICROSECONDS.toNanos(32_522L));
        if (caughtUpAfterHalfTheSendsWereLate.heldItsRate()) {
            throw new IllegalStateException("A run that reached 9635 of 20000 sends only after the "
                    + "next request was already due was reported as holding its rate, because it "
                    + "caught up and finished the window on time. A generator that fell that far "
                    + "behind offered the system a load with the shape of a burst rather than the "
                    + "cadence its figures are labeled with. The run read "
                    + caughtUpAfterHalfTheSendsWereLate.describe());
        }
        final Report lateOnceAndBadly = aScheduleThatFinishedOnTime(100L,
                TimeUnit.MICROSECONDS.toNanos(28_800L));
        if (lateOnceAndBadly.heldItsRate()) {
            throw new IllegalStateException("A run that lagged 28.8 milliseconds behind its schedule "
                    + "was reported as holding its rate on the strength of its late-send count "
                    + "alone. One stall long enough to swallow hundreds of intervals is a load the "
                    + "cadence on the label never described. The run read "
                    + lateOnceAndBadly.describe());
        }
        final Report anIdleMachine = aScheduleThatFinishedOnTime(126L,
                TimeUnit.MICROSECONDS.toNanos(246L));
        if (!anIdleMachine.heldItsRate()) {
            throw new IllegalStateException("A run with 126 late sends of 20000 and a worst lag of "
                    + "246 microseconds was refused. That is what an idle machine reads on this "
                    + "schedule, and a verdict that refuses it refuses every run there is. The run "
                    + "read " + anIdleMachine.describe());
        }
    }

    private static @NotNull Report aScheduleThatFinishedOnTime(final long lateSends,
                                                               final long worstSendLagNanos) {
        final long intervalNanos = NANOS_A_SECOND / DEFAULT_REQUESTS_PER_SECOND;
        return new Report(DEFAULT_REQUESTS, DEFAULT_REQUESTS_PER_SECOND, intervalNanos,
                DEFAULT_REQUESTS_PER_SECOND, lateSends, worstSendLagNanos, 1_100.0d, 2_200L, 3_300L,
                4_400L, 5_500L);
    }

    private static void aScheduleTooShortToHaveARateIsRefused() {
        try {
            new LatencyHarness(DEFAULT_REQUESTS_PER_SECOND, LEAST_REQUESTS - 1);
        } catch (final IllegalArgumentException expected) {
            return;
        }
        throw new IllegalStateException("A schedule of " + (LEAST_REQUESTS - 1) + " requests was "
                + "accepted. Its requests span no window, so the rate it would report is a division "
                + "by whatever the send itself took - a figure of a billion a second for a schedule "
                + "that sent once.");
    }

    private static void aBacklogTheHarnessCannotDrainIsRefusedAsARateRatherThanReportedAsLatency() {
        refuseARateThePipelineCannotDrain(MOST_REQUESTS_IN_FLIGHT, DEFAULT_REQUESTS_PER_SECOND);
        try {
            refuseARateThePipelineCannotDrain(MOST_REQUESTS_IN_FLIGHT + 1L,
                    DEFAULT_REQUESTS_PER_SECOND);
        } catch (final IllegalStateException expected) {
            return;
        }
        throw new IllegalStateException("A backlog of " + (MOST_REQUESTS_IN_FLIGHT + 1L)
                + " requests in flight was accepted. Nothing bounds the queue a send from this "
                + "thread enqueues onto, so the run either exhausts the heap or reports the time "
                + "its own requests spent waiting in that queue as the system's latency.");
    }

    // The socket run notices neither of the next two if they are wrong: a responder that replied
    // with its own clock, or a recorder that measured from the reply rather than from the due time,
    // would leave the outbound leg and the whole generator lag out of every sample and every check
    // that reads a Request would still pass.
    private static void aResponderHandsBackTheDueTimeItWasGiven() {
        final StallingConnection peer = new StallingConnection(0L, 1);
        final long dueAt = System.nanoTime() - THE_RECORDER_CHECKS_GAP_NANOS;
        new Responder(peer).onRequest(new Request(dueAt));
        if (peer.sends() != 1) {
            throw new IllegalStateException("A responder given one request sent " + peer.sends()
                    + " packets. Every sample this harness records is a reply that came back, so a "
                    + "responder that does not answer leaves the run without figures at all.");
        }
        final Packet<?> answered = peer.sentPacket(0);
        if (!(answered instanceof Reply reply)) {
            throw new IllegalStateException("A responder answered a request with " + answered
                    + " rather than a reply.");
        }
        if (reply.intendedSendNanos() != dueAt) {
            throw new IllegalStateException("A responder was given a request due at " + dueAt
                    + " and answered with " + reply.intendedSendNanos() + ". The due time is the "
                    + "only thing that travels, and a responder that stamps a reply with its own "
                    + "clock deletes the outbound leg and the whole of the generator's lag from "
                    + "every sample - which is coordinated omission reached from the far end.");
        }
    }

    private static void aRecorderRecordsTheGapBetweenADueTimeAndTheReplyThatCarriesItBack() {
        final Histogram latencies = autoResizingHistogram();
        final CountDownLatch replies = new CountDownLatch(3);
        final Recorder recorder = new Recorder(latencies, replies);

        recorder.onReply(new Reply(System.nanoTime() - THE_RECORDER_CHECKS_GAP_NANOS));
        if (latencies.getTotalCount() != 1L) {
            throw new IllegalStateException("A recorder given one reply recorded "
                    + latencies.getTotalCount() + " samples.");
        }
        final long recorded = latencies.getMaxValue();
        if (recorded < THE_RECORDER_CHECKS_GAP_NANOS
                || recorded > THE_RECORDER_CHECKS_GAP_NANOS + THE_RECORDER_CHECKS_SLACK_NANOS) {
            throw new IllegalStateException("A reply whose request was due "
                    + THE_RECORDER_CHECKS_GAP_NANOS + " nanoseconds ago was recorded as " + recorded
                    + ". A sample is the arrival measured from the due time and from nothing else: "
                    + "measured from when the request left, it would be a round trip with the "
                    + "backlog quietly removed.");
        }

        // A reply cannot outrun the due time of the request that carries it, and a sample that says
        // it did has to leave the histogram alone rather than close the connection: this runs on the
        // event loop, where a listener that throws ends the conversation and gets reported as a peer
        // that went away.
        recorder.onReply(new Reply(System.nanoTime() + THE_RECORDER_CHECKS_SLACK_NANOS));
        if (recorder.repliesThatArrivedBeforeTheirRequestWasDue() != 1L
                || latencies.getTotalCount() != 1L) {
            throw new IllegalStateException("A reply that arrived before its request was due was "
                    + "counted " + recorder.repliesThatArrivedBeforeTheirRequestWasDue()
                    + " times and left the histogram holding " + latencies.getTotalCount()
                    + " samples. It has to be counted once and recorded never.");
        }

        // A quarter of an hour of clock is the sample a suspended machine produces, and the
        // histogram this harness records into grows to hold it rather than refusing it on the event
        // loop. A bounded histogram covers whole powers of two, so the value here has to sit above
        // the ceiling a range of a few minutes actually reaches - just over nine minutes - or a
        // bounded one would swallow it and this check would pass over a recorder that throws.
        final long aVeryLongPause = TimeUnit.MINUTES.toNanos(15);
        recorder.onReply(new Reply(System.nanoTime() - aVeryLongPause));
        if (latencies.getTotalCount() != 2L || latencies.getMaxValue() < aVeryLongPause) {
            throw new IllegalStateException("A sample of " + aVeryLongPause + " nanoseconds left the "
                    + "histogram holding " + latencies.getTotalCount() + " samples with a maximum of "
                    + latencies.getMaxValue() + ". A pause longer than the range a fixed histogram "
                    + "covers is a suspended machine or a debugger, not a defect for a recording "
                    + "listener to throw about.");
        }
        if (recorder.samplesTheHistogramRefused() != 0L || replies.getCount() != 0L) {
            throw new IllegalStateException("Three replies left "
                    + recorder.samplesTheHistogramRefused() + " refused by the histogram and "
                    + replies.getCount() + " still outstanding. Every reply counts down, whether or "
                    + "not its sample could be recorded, or the run waits out its timeout and is "
                    + "refused as a peer that stopped answering.");
        }
    }

    // Exact equality rather than a tolerance: a schedule that drifted with the sends would space its
    // due times by whatever the stall cost, and one that did not drift spaces them by the interval
    // and by nothing else. There is no third answer for a band to sit between.
    private static void aScheduleAdvancesByItsOwnIntervalHoweverLateTheSendsActuallyWent(
            final @NotNull LatencyHarness harness, final @NotNull StallingConnection peer) {
        for (int sequence = 1; sequence < peer.sends(); sequence++) {
            final long advance = peer.dueAt(sequence) - peer.dueAt(sequence - 1);
            if (advance != harness.intervalNanos) {
                throw new IllegalStateException("Request " + sequence + " was due " + advance
                        + " nanoseconds after the one before it, on a schedule whose interval is "
                        + harness.intervalNanos + ". Every send in this check was stalled for "
                        + THE_STALLED_CHECKS_STALL_NANOS + " nanoseconds, so a schedule that took "
                        + "its next due time from when the last send actually happened would space "
                        + "them by the stall instead. A target rate is only constant while nothing "
                        + "the sends do can move it.");
            }
        }
    }

    // The one check that tells the two techniques apart. Under a schedule the sends cannot move, the
    // last request in this run is handed over whole stalls after it was due; a harness that stamped
    // each request with the moment it actually left would hand over a request that is due now.
    private static void aRequestCarriesTheTimeItWasDueRatherThanTheTimeItWasSent(
            final @NotNull StallingConnection peer) {
        final int last = peer.sends() - 1;
        final long behind = peer.handedOverAt(last) - peer.dueAt(last);
        if (behind < THE_STALLED_CHECKS_STALL_NANOS) {
            throw new IllegalStateException("The last request was handed over " + behind
                    + " nanoseconds after it was due, on a run in which every send was stalled for "
                    + THE_STALLED_CHECKS_STALL_NANOS + " nanoseconds and the generator was therefore "
                    + "whole stalls behind by the end. A request carrying the moment it actually "
                    + "left would read as due at that same moment, and every sample taken against it "
                    + "would be a round trip with the backlog quietly removed - which is coordinated "
                    + "omission arrived at by another road.");
        }
    }

    private static void aGeneratorThatCannotKeepUpCountsEverySendItWasLateForAndRefusesTheRate(
            final @NotNull LatencyHarness harness, final @NotNull Cadence cadence) {
        final Report report = harness.reportOf(cadence, autoResizingHistogram());
        final long unavoidablyLate = harness.requests - 1L;
        if (report.lateSends() < unavoidablyLate) {
            throw new IllegalStateException("Only " + report.lateSends() + " of "
                    + harness.requests + " sends were counted late, on a run whose every send was "
                    + "stalled for longer than the interval and which therefore fell a further "
                    + "interval behind on each one. A harness that does not notice a send it reached "
                    + "after the next request was already due cannot report having fallen behind.");
        }
        final long leastWorstLag = unavoidablyLate * (THE_STALLED_CHECKS_STALL_NANOS
                - harness.intervalNanos);
        if (report.worstSendLagNanos() < leastWorstLag) {
            throw new IllegalStateException("The worst lag was reported as "
                    + report.worstSendLagNanos() + " nanoseconds where the stalls alone put the last "
                    + "send at least " + leastWorstLag + " nanoseconds past its due time.");
        }
        if (report.heldItsRate()) {
            throw new IllegalStateException("A run stalled for "
                    + THE_STALLED_CHECKS_STALL_NANOS + " nanoseconds a send was reported as holding "
                    + harness.requestsPerSecond + " requests a second. A harness that cannot tell it "
                    + "fell behind labels its figures with a rate they were not taken at. The run "
                    + "read " + report.describe());
        }
    }

    // The generator never sends before a request is due, so the window it spent can only be longer
    // than the one the schedule laid out, and the rate it achieved can only be slower than the one
    // it scheduled. A report that claims otherwise divided its requests by one interval too few.
    private static void aRunNeverClaimsToHaveSentFasterThanItsOwnScheduleAllowed(
            final @NotNull Report report) {
        if (report.achievedRequestsPerSecond() > report.scheduledRequestsPerSecond()) {
            throw new IllegalStateException("A run scheduled at "
                    + report.scheduledRequestsPerSecond() + " requests a second reported achieving "
                    + report.achievedRequestsPerSecond() + ". Nothing in the loop can send early, so "
                    + "the excess is arithmetic: the requests span one interval fewer than there are "
                    + "requests, and a rate divided by the wrong window flatters every run by that "
                    + "same factor - which at a hundred requests is the whole of the tolerance the "
                    + "verdict has to work with.");
        }
    }

    private @NotNull Report reportOf(final @NotNull Cadence cadence,
                                     final @NotNull Histogram latencies) {
        return new Report(this.requests, this.requestsPerSecond, this.intervalNanos,
                cadence.achievedRequestsPerSecond(), cadence.lateSends(),
                cadence.worstSendLagNanos(), latencies.getMean(),
                latencies.getValueAtPercentile(99.9d),
                latencies.getValueAtPercentile(99.99d),
                latencies.getValueAtPercentile(99.999d),
                latencies.getMaxValue());
    }

    // Auto-resizing rather than bounded, because the largest sample this harness can produce is not
    // bounded by anything it controls: a sample is the arrival measured from the due time, and a
    // machine suspended mid-schedule comes back minutes late. Recording happens on the event loop,
    // where a value outside a fixed range would throw, close the connection, and be reported as a
    // peer that went away.
    private static @NotNull Histogram autoResizingHistogram() {
        return new Histogram(SIGNIFICANT_DIGITS);
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(ECHO)
                .declareInitialPhase(ECHO)
                .register(ECHO, PacketDirection.TO_ACCEPTOR, REQUEST_ID,
                        Request.class, RequestListener.class, new RequestCodec())
                .register(ECHO, PacketDirection.TO_INITIATOR, REPLY_ID,
                        Reply.class, ReplyListener.class, new ReplyCodec())
                .build();
    }

    private static @NotNull InetSocketAddress ephemeral() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    }

    /**
     * What one run measured, both about the system it drove and about the schedule it held.
     *
     * <p>Every latency figure is in nanoseconds and every one of them is a completion measured from
     * the moment its request was due, never from the moment it left. The three cadence figures -
     * {@code achievedRequestsPerSecond}, {@code lateSends} and {@code worstSendLagNanos} - are about
     * the generator itself, which is the one thing a latency distribution cannot say about the
     * instrument that produced it. The last two are the ones that see a generator preempted in the
     * middle of a schedule: it catches up afterwards, so the rate it achieved over the whole window
     * looks untouched.
     *
     * {@snippet lang=java :
     * LatencyHarness.Report report = new LatencyHarness(20_000, 20_000).run();
     * if (report.heldItsRate()) {
     *     System.getLogger("latency").log(System.Logger.Level.INFO, report.describe());
     * }
     * }
     *
     * @param requests                  how many requests the schedule held
     * @param requestsPerSecond         the rate the generator was asked to hold
     * @param intervalNanos             the cadence actually scheduled, which is the requested rate
     *                                  divided into a second and truncated, and therefore quicker
     *                                  than the rate asked for whenever it does not divide evenly
     * @param achievedRequestsPerSecond the rate it actually sent at, over the window from the first
     *                                  request's due time to the last send returning, which spans
     *                                  one interval fewer than it holds requests
     * @param lateSends                 how many sends the generator reached only after the next
     *                                  request was already due
     * @param worstSendLagNanos         the largest gap between a request's due time and the moment
     *                                  the generator got round to sending it
     * @param meanNanos                 the mean latency, which is never reported on its own
     * @param p999Nanos                 the latency at the 99.9th percentile
     * @param p9999Nanos                the latency at the 99.99th percentile
     * @param p99999Nanos               the latency at the 99.999th percentile
     * @param maxNanos                  the largest latency any single request saw
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public record Report(long requests,
                         int requestsPerSecond,
                         long intervalNanos,
                         double achievedRequestsPerSecond,
                         long lateSends,
                         long worstSendLagNanos,
                         double meanNanos,
                         long p999Nanos,
                         long p9999Nanos,
                         long p99999Nanos,
                         long maxNanos) {

        /**
         * Returns the rate the cadence in {@link #intervalNanos()} actually lays out.
         *
         * <p>This is what {@link #heldItsRate()} measures the achieved rate against, rather than
         * {@link #requestsPerSecond()}: the interval is truncated, so the schedule is quicker than
         * the rate asked for whenever a second does not divide evenly by it, and a run compared
         * against the slower of the two labels would be credited with holding a cadence it never
         * scheduled.
         *
         * @return the requests a second the schedule laid out
         */
        public double scheduledRequestsPerSecond() {
            return NANOS_A_SECOND / (double) this.intervalNanos;
        }

        /**
         * Returns whether the generator held the schedule this report is labeled with.
         *
         * <p>Three things have to hold together, and the last two are the ones that matter. The
         * achieved rate has to be within one percent of the rate the schedule laid out. No more
         * than two percent of the sends may have been reached after the next request was already
         * due. And no single send may have lagged more than two milliseconds behind its due time.
         * The rate alone is not enough: an overdue request waits for nothing, so a generator that
         * was preempted sends back to back until it has caught up and finishes its window at very
         * nearly the rate it was asked for, whatever happened in the middle of it.
         *
         * <p>False means the figures describe a load with a different shape from the one their
         * label claims, which makes every percentile in them unreadable rather than merely
         * pessimistic. It says nothing about whether the system under test was fast: the generator
         * is what fell behind, and no latency this report carries is read to decide it.
         *
         * @return {@code true} when the rate, the late-send count and the worst lag all say the
         *         schedule was held
         */
        public boolean heldItsRate() {
            return this.achievedRequestsPerSecond
                    >= scheduledRequestsPerSecond() * MINIMUM_HELD_RATE_FRACTION
                    && this.lateSends <= this.requests * MOST_LATE_SENDS_FRACTION
                    && this.worstSendLagNanos <= WORST_TOLERATED_SEND_LAG_NANOS;
        }

        /**
         * Returns the whole report as one line, in microseconds.
         *
         * <p>Every figure this record carries appears in it: the cadence the schedule laid out, the
         * cadence the generator held, the mean, and the percentiles from p99.9 upward. The mean is
         * never printed alone, because a mean hides exactly the tail this harness exists to expose.
         *
         * @return a line for a log rather than for parsing
         */
        public @NotNull String describe() {
            return String.format(Locale.ROOT,
                    "%d requests at %d a second, scheduled %d ns apart for %.0f a second, achieved "
                            + "%.0f a second; %d late sends, worst lag %.1f us; latency mean %.1f us "
                            + "p99.9 %.1f us p99.99 %.1f us p99.999 %.1f us max %.1f us",
                    this.requests, this.requestsPerSecond, this.intervalNanos,
                    scheduledRequestsPerSecond(), this.achievedRequestsPerSecond, this.lateSends,
                    this.worstSendLagNanos / NANOS_A_MICROSECOND,
                    this.meanNanos / NANOS_A_MICROSECOND, this.p999Nanos / NANOS_A_MICROSECOND,
                    this.p9999Nanos / NANOS_A_MICROSECOND, this.p99999Nanos / NANOS_A_MICROSECOND,
                    this.maxNanos / NANOS_A_MICROSECOND);
        }
    }

    // What the generator learned about itself while it ran, kept apart from what it learned about
    // the peer so that neither can be mistaken for the other.
    private record Cadence(long lateSends, long worstSendLagNanos, double achievedRequestsPerSecond) {
    }

    interface RequestListener extends PacketListener {

        void onRequest(@NotNull Request packet);
    }

    interface ReplyListener extends PacketListener {

        void onReply(@NotNull Reply packet);
    }

    // The due time travels on the wire and comes back, so nothing has to correlate a reply with a
    // request across the two threads that would otherwise both need the table.
    record Request(long intendedSendNanos) implements Packet<RequestListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeLong(this.intendedSendNanos);
        }

        @Override
        public void handle(final @NotNull RequestListener listener) {
            listener.onRequest(this);
        }
    }

    record Reply(long intendedSendNanos) implements Packet<ReplyListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeLong(this.intendedSendNanos);
        }

        @Override
        public void handle(final @NotNull ReplyListener listener) {
            listener.onReply(this);
        }
    }

    record RequestCodec() implements Codec<Request> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Request value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Request decode(final @NotNull PacketBuffer buffer) {
            return new Request(buffer.readLong());
        }
    }

    record ReplyCodec() implements Codec<Reply> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Reply value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Reply decode(final @NotNull PacketBuffer buffer) {
            return new Reply(buffer.readLong());
        }
    }

    // Runs on the accepted connection's event loop and does the least a peer can do: hand the due
    // time straight back, so that what the harness measures is the round trip and not this listener.
    static final class Responder implements RequestListener {

        private final Connection connection;

        Responder(final @NotNull Connection connection) {
            this.connection = connection;
        }

        @Override
        public void onRequest(final @NotNull Request packet) {
            this.connection.send(new Reply(packet.intendedSendNanos()));
        }
    }

    // A peer that takes a fixed, deliberately long time over every send, which is what forces a
    // request's due time and the moment it actually left far enough apart for the schedule checks to
    // tell them apart, and which keeps every packet it was handed so that a responder can be asked
    // what it answered. Driven only from one thread, so the ordering this interface promises across
    // threads holds here for want of a second thread to break it. Nothing but send is ever reached:
    // the generator loop asks a connection for nothing else.
    static final class StallingConnection implements Connection {

        private final long stallNanos;

        private final Packet<?>[] sent;

        private final long[] handedOverAt;

        private int sends;

        StallingConnection(final long stallNanos, final int requests) {
            this.stallNanos = stallNanos;
            this.sent = new Packet<?>[requests];
            this.handedOverAt = new long[requests];
        }

        int sends() {
            return this.sends;
        }

        @NotNull Packet<?> sentPacket(final int sequence) {
            return this.sent[sequence];
        }

        long dueAt(final int sequence) {
            return ((Request) this.sent[sequence]).intendedSendNanos();
        }

        long handedOverAt(final int sequence) {
            return this.handedOverAt[sequence];
        }

        @Override
        public void send(final @NotNull Packet<?> packet) {
            this.handedOverAt[this.sends] = System.nanoTime();
            this.sent[this.sends] = packet;
            this.sends++;
            final long until = System.nanoTime() + this.stallNanos;
            while (System.nanoTime() - until < 0L) {
                Thread.onSpinWait();
            }
        }

        @Override
        public @NotNull PhaseId phase() {
            throw new UnsupportedOperationException(unreached("phase"));
        }

        @Override
        public void enterPhase(final @NotNull PhaseId phase) {
            throw new UnsupportedOperationException(unreached("enterPhase"));
        }

        @Override
        public @NotNull ConnectionAttributes attributes() {
            throw new UnsupportedOperationException(unreached("attributes"));
        }

        @Override
        public @NotNull SocketAddress remoteAddress() {
            throw new UnsupportedOperationException(unreached("remoteAddress"));
        }

        @Override
        public void close() {
            throw new UnsupportedOperationException(unreached("close"));
        }

        @Override
        public void onClose(final @NotNull CloseListener listener) {
            throw new UnsupportedOperationException(unreached("onClose"));
        }

        private static @NotNull String unreached(final @NotNull String method) {
            return "The generator loop only ever sends, so " + method + " on this stand-in peer is "
                    + "unreachable. Reaching it means the loop grew a second thing it does to a "
                    + "connection, and this class has to grow an answer for it rather than a "
                    + "silence.";
        }
    }

    // Runs on the client connection's own event loop, which is the only thread that ever touches the
    // histogram: the generator reads it after the latch below has released it and not before.
    static final class Recorder implements ReplyListener {

        private final Histogram latencies;

        private final CountDownLatch replies;

        // Read by the generator thread on paths that do not wait for the latch, so they are atomic
        // rather than plain. They are touched only when a sample cannot be recorded, which is never
        // on a healthy run.
        private final AtomicLong early = new AtomicLong();

        private final AtomicLong refused = new AtomicLong();

        Recorder(final @NotNull Histogram latencies, final @NotNull CountDownLatch replies) {
            this.latencies = latencies;
            this.replies = replies;
        }

        long repliesThatArrivedBeforeTheirRequestWasDue() {
            return this.early.get();
        }

        long samplesTheHistogramRefused() {
            return this.refused.get();
        }

        @Override
        public void onReply(final @NotNull Reply packet) {
            // Nothing here is allowed to throw. This is the connection's event loop, and a listener
            // that throws closes the connection - which the run would then report as a peer that
            // stopped answering, offering three explanations for a fault that was the recorder's.
            final long sampleNanos = System.nanoTime() - packet.intendedSendNanos();
            if (sampleNanos < 0L) {
                this.early.incrementAndGet();
            } else {
                try {
                    this.latencies.recordValue(sampleNanos);
                } catch (final ArrayIndexOutOfBoundsException outsideTheRange) {
                    this.refused.incrementAndGet();
                }
            }
            this.replies.countDown();
        }
    }
}
