package de.splatgames.aether.connex.benchmarks.dispatch;

import io.netty.util.concurrent.DefaultEventExecutorGroup;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.EventExecutorGroup;
import org.HdrHistogram.Histogram;

import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

// What one offloaded packet pays before its handler starts, and what the same work costs where the
// event loop would already have run it. A measurement instrument, not a Surefire test and not a JMH
// benchmark: what it produces is a wall clock reading, which this module's own charter reports rather
// than gates on, and there is no defensible pass/fail threshold on a handover latency to hang a build
// on. It exists because the working agreements named a cost for offloading that nothing in this
// repository had ever measured.
//
// Run it directly with java rather than through Surefire, so that the JVM the figure belongs to is the
// operator's rather than a fork's. This module declares netty-common directly (see this module's own
// pom.xml) precisely so that a plain `mvn dependency:build-classpath` on this module already contains
// what this file imports, rather than requiring the operator to know it arrives transitively through
// aether-connex-core and add it by hand:
//
//   mvn -pl aether-connex-benchmarks -am compile
//   mvn -pl aether-connex-benchmarks dependency:build-classpath -Dmdep.outputFile=cp.txt
//   java -cp aether-connex-benchmarks/target/classes:$(cat aether-connex-benchmarks/cp.txt) \
//        de.splatgames.aether.connex.benchmarks.dispatch.OffloadCostDriver [trials] [hops] [burst]
//
// <trials> is how many independent measurements to print, <hops> how many handovers each percentile is
// taken over, and <burst> how many tasks the saturated, submit-only and inline figures are amortized
// across.
//
// Four figures a trial:
//
//   handover    - nanoseconds from immediately before execute() to the task's first instruction, with
//                 the target executor idle between hops and therefore parked. That is what an offloaded
//                 packet on a connection that keeps up - one whose thread goes idle between packets and
//                 is woken for the next one - actually pays, and it is reported as percentiles rather
//                 than as a mean because a park and an unpark have a tail a mean hides.
//   saturated   - nanoseconds a task, amortized, when the whole burst is handed over back to back with
//                 no waiting between submissions and the executor's queue never empties. This is not a
//                 busy connection that is merely keeping up - that connection still parks between
//                 packets and pays the handover figure above - it is a connection whose backlog is
//                 growing faster than one thread can drain it. Nothing here claims that is the common
//                 case; it is the other end of the same trade, printed because it is the figure a
//                 connection that has fallen behind sees.
//   submit-only - nanoseconds a task spent purely in the submitting thread's execute() calls, timed
//                 across the same burst without waiting for any task to finish. Printed beside saturated
//                 because the two are close: most of what "saturated" reads is the cost of calling
//                 execute() against a queue that is never empty, not anything the offload thread does
//                 with the task once it is queued.
//   inline      - nanoseconds for the same Runnable invoked directly on the calling thread. That is the
//                 floor of what running on the event loop costs, since running work where it already is
//                 costs a call and nothing else.
//
// What this establishes: the absolute cost of one ordered offload hop on the machine it is run on, in
// both regimes, and how much of the saturated regime is submission cost rather than execution cost.
// What it does not establish: the cost of a packet dispatch. This module may not import core.internal
// - the architecture rule that keeps internals internal has no exemption for a benchmark - so
// PacketDispatcher is out of reach here and the inline figure is taken over a trivial Runnable instead.
// That makes handover divided by inline an upper bound on "how many times a dispatch does an offload
// cost", because a real dispatch costs strictly more than a direct call and a larger denominator only
// shrinks the ratio. A printed ratio below a claimed one therefore refutes the claim; a printed ratio
// above it establishes nothing.
//
// This file is the one place the actual figures are recorded. Nowhere else in this repository repeats
// the digits below - not the working agreements, not DispatchMode's javadoc, not
// OrderedOffloadDispatcher's javadoc - because a number copied into a second file is a number nobody
// re-runs; those places name this driver and describe the shape of the answer instead. Re-run this
// driver for a current reading rather than trusting a reading recorded here after the machine or the
// JDK has changed.
//
// What it read, ten trials across two runs of five trials of 20000 hops and 200000 tasks each, on
// the reference machine this module's package documentation names, with no JVM flags:
//
//   handover, microseconds        p50 11.8-12.4   p99 22.0-28.8   mean 12.2-12.9   max 86-731
//   saturated, nanoseconds a task     84-170
//   submit-only, nanoseconds a task   68-155
//   inline, nanoseconds a task        6.5-9.6
//   handover p50 / inline             1244-1884x
//   saturated / inline                 12.7-24.5x
//
// The two regimes are two orders of magnitude apart, which is the finding: an offload hop costs
// microseconds while the connection's thread keeps going back to sleep between packets, and a couple
// hundred nanoseconds once the queue in front of that thread never empties. No single adjective is
// right for both, and the second regime is not "a busy connection" - it is a connection whose backlog
// is growing, which is the state the class-level javadoc's own backlog section already treats as a
// problem, not a steady one. The submit-only figure sits close enough to the saturated figure that most
// of the saturated regime is the cost of calling execute() against a queue that already has work in it,
// not the cost of the offload thread doing anything with the task.
//
// The handover's own maximum is an observed outlier from one run, not a rate: a parked thread is woken
// by the operating system's scheduler and nothing here has a claim on when that happens, and reading
// "one hop in twenty thousand waited N milliseconds" out of one run's maximum is not a frequency any
// number of further runs was taken to confirm. The two ratios are upper bounds, for the reason stated
// two paragraphs up.
//
// The executor measured is the one OrderedOffloadDispatcher pins for a connection: a child of a
// DefaultEventExecutorGroup, which Netty documents as executing every submitted task in a serial
// fashion. It is built here directly rather than through that class because this module may not reach
// it, and it is the same object either way - that class chooses one child per connection and adds
// nothing to a submission.
final class OffloadCostDriver {

    // A logger rather than System.out: ModuleBoundaryTest.noPrintingToStandardStreams forbids the
    // latter everywhere but de.splatgames.aether.connex.examples, and the destination stays the
    // operator's to redirect rather than hardcoded.
    private static final Logger LOG = Logger.getLogger(OffloadCostDriver.class.getName());

    private static final long HIGHEST_TRACKABLE_NANOS = TimeUnit.SECONDS.toNanos(10);

    private static final int SIGNIFICANT_DIGITS = 3;

    private static final int WARMUP_HOPS = 2_000;

    private static final int WARMUP_BURST = 50_000;

    private static long guard;

    private OffloadCostDriver() {
    }

    public static void main(final String[] args) throws Exception {
        final int trials = args.length > 0 ? Integer.parseInt(args[0]) : 5;
        final int hops = args.length > 1 ? Integer.parseInt(args[1]) : 20_000;
        final int burst = args.length > 2 ? Integer.parseInt(args[2]) : 200_000;

        final EventExecutorGroup group =
                new DefaultEventExecutorGroup(1, new DefaultThreadFactory("connex-offload-cost"));
        try {
            final EventExecutor executor = group.next();
            measureHandover(executor, WARMUP_HOPS);
            amortizedNanosPerTask(executor, WARMUP_BURST);
            submitOnlyNanosPerTask(executor, WARMUP_BURST);
            inlineNanosPerTask(WARMUP_BURST);

            for (int trial = 1; trial <= trials; trial++) {
                final Histogram handover = measureHandover(executor, hops);
                final double saturated = amortizedNanosPerTask(executor, burst);
                final double submitOnly = submitOnlyNanosPerTask(executor, burst);
                final double inline = inlineNanosPerTask(burst);
                final double idle = handover.getValueAtPercentile(50.0d);
                LOG.log(Level.INFO, String.format(Locale.ROOT,
                        "trial %d/%d handover p50=%.2f us p99=%.2f us max=%.2f us mean=%.2f us | "
                                + "saturated=%.1f ns a task | submitOnly=%.1f ns a task | "
                                + "inline=%.1f ns a task | handover/inline=%.0fx saturated/inline=%.1fx",
                        trial, trials,
                        idle / 1000.0d,
                        handover.getValueAtPercentile(99.0d) / 1000.0d,
                        handover.getMaxValue() / 1000.0d,
                        handover.getMean() / 1000.0d,
                        saturated, submitOnly, inline, idle / inline, saturated / inline));
            }
        } finally {
            group.shutdownGracefully(0, 2, TimeUnit.SECONDS).await();
        }
        LOG.log(Level.INFO, () -> "guard=" + guard);
    }

    // One hop a round trip on purpose: waiting for each task to finish before submitting the next is
    // what leaves the executor's thread parked, and a driver that submitted without waiting would
    // measure a queue rather than a handover. started.countDown() runs in a finally so that a value
    // rejected by the histogram - anything at or above HIGHEST_TRACKABLE_NANOS, which recordValue
    // throws on rather than silently clamping - still releases the latch instead of leaving await()
    // blocked forever on the one hop that reported it.
    private static Histogram measureHandover(final EventExecutor executor, final int hops)
            throws InterruptedException {
        final Histogram histogram = new Histogram(HIGHEST_TRACKABLE_NANOS, SIGNIFICANT_DIGITS);
        for (int hop = 0; hop < hops; hop++) {
            final CountDownLatch started = new CountDownLatch(1);
            final long submittedAt = System.nanoTime();
            executor.execute(() -> {
                try {
                    final long startedAt = System.nanoTime();
                    histogram.recordValue(startedAt - submittedAt);
                } finally {
                    started.countDown();
                }
            });
            started.await();
        }
        return histogram;
    }

    private static double amortizedNanosPerTask(final EventExecutor executor, final int burst)
            throws InterruptedException {
        final CountDownLatch done = new CountDownLatch(burst);
        final Runnable task = task(done);
        final long startedAt = System.nanoTime();
        for (int submitted = 0; submitted < burst; submitted++) {
            executor.execute(task);
        }
        done.await();
        return (System.nanoTime() - startedAt) / (double) burst;
    }

    // Isolates what amortizedNanosPerTask cannot: the submitting thread's own execute() cost, timed
    // across the burst without waiting for a single task to finish. The wait happens afterward, so it
    // does not leak into this measurement and does not leak into the next call's warm state either.
    private static double submitOnlyNanosPerTask(final EventExecutor executor, final int burst)
            throws InterruptedException {
        final CountDownLatch done = new CountDownLatch(burst);
        final Runnable task = task(done);
        final long startedAt = System.nanoTime();
        for (int submitted = 0; submitted < burst; submitted++) {
            executor.execute(task);
        }
        final long submitElapsed = System.nanoTime() - startedAt;
        done.await();
        return submitElapsed / (double) burst;
    }

    // The same Runnable instance and the same countdown as the saturated figure, invoked rather than
    // handed over, so that the two readings differ by the handover and by nothing else.
    private static double inlineNanosPerTask(final int burst) {
        final CountDownLatch done = new CountDownLatch(burst);
        final Runnable task = task(done);
        final long startedAt = System.nanoTime();
        for (int run = 0; run < burst; run++) {
            task.run();
        }
        return (System.nanoTime() - startedAt) / (double) burst;
    }

    private static Runnable task(final CountDownLatch done) {
        return () -> {
            guard += 1;
            done.countDown();
        };
    }
}
