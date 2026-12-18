package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.core.internal.jfr.CostRecordingSupport;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import jdk.jfr.Recording;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordingFile;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// What a connection pays for the blocked-loop watch, and what one report pays for the stack trace it
// carries. Allocation is measured with jdk.ThreadAllocationStatistics through CostRecordingSupport,
// on the event loop's own thread because that is the thread a watch is started and released from.
//
//   mvn -pl aether-connex-core -am test -Dtest=BlockedLoopWatchCostTest
//
//                                                this class    whole      -XX:-DoEscape
//                                                     alone   module           Analysis
//   watch and release, the detector disabled            0.00     0.00               0.00
//   watch and release, the detector watching           24.00    24.00              24.00
//
// The distance between the rows is the handle a watch hands back. The disabled row is the whole of
// what a deployment that never turns this on pays per connection: no handle, no registry entry, no
// thread and no task submitted to a loop that could otherwise have stayed parked. A million
// connections on one loop share one watch and one canary, which is asserted below rather than
// assumed, because a watcher that multiplied its work by connection count would read the same here.
//
// The enabled row is the anchor, and it would read zero if the counter had stopped or the watch had
// been deleted. The handle is stored into a static field before it is released, because that is what
// the production path does with it - ConnexChannel keeps it on the connection until the uninstall or
// the close - and a handle that never left the method it was made in is a handle C2 is allowed to
// remove, which would make the anchor read zero for a reason that has nothing to do with the watch.
class BlockedLoopWatchCostTest {

    // Enough that a handle's twenty-four bytes show as tens of bytes a connection rather than as
    // sampling noise: the counter's own floor across a thread's life is a few hundred bytes.
    private static final int CONNECTIONS = 1_000_000;

    private static final int WARMUP = 200_000;

    // Far fewer, because each of these brings a foreign thread to a safepoint.
    private static final int TRACES = 500;

    private static final int TRACE_WARMUP = 100;

    // A handle is two references and a boolean behind an object header, twenty-four bytes with
    // compressed oops. The floor asks for two thirds of one, so that a field added or removed does
    // not turn a passing measurement into a failing one.
    private static final double ONE_HANDLE = 16.0d;

    // The disabled path allocates nothing at all, and this leaves room for the counter reading a few
    // hundred bytes of thread scaffolding across a million calls.
    private static final double NOTHING_PER_CONNECTION = 1.0d;

    // Between four and eight microseconds a trace over the twelve frames an idle loop thread carries.
    // The ceiling is three orders of magnitude above that, because what this has to rule out is a
    // safepoint operation costing milliseconds rather than one costing microseconds, and a wall-clock
    // reading on a shared machine is not worth a tight bound. The detector takes at most one trace
    // per stuck episode per loop, so this is a per-report cost and never a per-packet one.
    private static final double A_SAFEPOINT_AND_SLACK_MILLIS = 5.0d;

    private static final int WAIT_SECONDS = 120;

    // Where the handle is parked so that it escapes the loop that made it, the same way the
    // connection it belongs to parks it in production.
    static BlockedLoopDetector.Watch handed;

    static long guard;

    private EventLoopGroup loops;

    @BeforeEach
    void startEventLoops() {
        this.loops = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
    }

    @AfterEach
    void stopEventLoops() throws InterruptedException {
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void aWatchingDetectorCostsOneHandleAConnectionAndOneWatchAndCanaryPerLoop() throws Exception {
        // Far longer than this measurement runs for, so the watcher thread probes the loop once and
        // then sleeps through the readings rather than queueing a canary behind them.
        final BlockedLoopDetector watching = BlockedLoopDetector.reportingAfter(TimeUnit.SECONDS.toMillis(30));
        final EventLoop loop = this.loops.next();
        final String loopThread = onTheLoop(loop, () -> Thread.currentThread().getName());

        // Held for the whole measurement so that the count for this loop never falls to zero, which
        // would otherwise stop and restart the watcher thread once per iteration.
        final BlockedLoopDetector.Watch held = onTheLoop(loop, () -> watching.watch(loop));
        final double perConnection;
        try {
            onTheLoop(loop, () -> {
                watchAndRelease(watching, loop, WARMUP);
                return null;
            });

            final Path recorded = Files.createTempFile("blocked-loop-watch-cost", ".jfr");
            final Map<String, Long> allocated;
            try {
                try (Recording counter = CostRecordingSupport.newAllocationCounter()) {
                    counter.start();
                    onTheLoop(loop, () -> {
                        sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                        watchAndRelease(watching, loop, CONNECTIONS);
                        sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                        return null;
                    });
                    counter.stop();
                    counter.dump(recorded);
                }
                allocated = allocatedPerThread(recorded, loopThread);
            } finally {
                Files.deleteIfExists(recorded);
            }
            perConnection = allocated.get(loopThread) / (double) CONNECTIONS;

            assertThat(watching.watchedLoopCount())
                    .as("a million connections on one loop are one watch, which is what makes the "
                            + "canary a cost per loop rather than a cost per connection")
                    .isOne();
        } finally {
            held.release();
        }
        System.out.printf("blocked-loop watch, watching: %.4f bytes a connection%n", perConnection);

        assertThat(perConnection)
                .as("the handle a watching detector hands back is the whole of what a connection "
                        + "pays; this is the reading that would be zero if the counter had stopped or "
                        + "the watch had been deleted")
                .isGreaterThanOrEqualTo(ONE_HANDLE);
    }

    @Test
    void aDisabledWatchAllocatesNothingAtAllPerConnection() throws Exception {
        final BlockedLoopDetector disabled = BlockedLoopDetector.disabled();
        final EventLoop loop = this.loops.next();
        final String loopThread = onTheLoop(loop, () -> Thread.currentThread().getName());

        onTheLoop(loop, () -> {
            watchAndRelease(disabled, loop, WARMUP);
            return null;
        });

        final Path recorded = Files.createTempFile("blocked-loop-watch-disabled-cost", ".jfr");
        final Map<String, Long> allocated;
        try {
            try (Recording counter = CostRecordingSupport.newAllocationCounter()) {
                counter.start();
                onTheLoop(loop, () -> {
                    sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                    watchAndRelease(disabled, loop, CONNECTIONS);
                    sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork();
                    return null;
                });
                counter.stop();
                counter.dump(recorded);
            }
            allocated = allocatedPerThread(recorded, loopThread);
        } finally {
            Files.deleteIfExists(recorded);
        }

        final double perConnection = allocated.get(loopThread) / (double) CONNECTIONS;
        System.out.printf("blocked-loop watch, disabled: %.4f bytes a connection%n", perConnection);

        assertThat(disabled.watchedLoopCount())
                .as("nothing was registered, so no thread was started and no task was ever submitted "
                        + "to a loop that could have stayed parked")
                .isZero();
        assertThat(perConnection)
                .as("a deployment that never turns this on pays a thread comparison, a field read and "
                        + "a shared handle - not an object a connection")
                .isLessThan(NOTHING_PER_CONNECTION);
    }

    @Test
    void readingTheStackOfALoopThreadCostsOneSafepointAndIsPaidOncePerStuckEpisode() throws Exception {
        final EventLoop loop = this.loops.next();
        final Thread loopThread = onTheLoop(loop, Thread::currentThread);

        for (int trace = 0; trace < TRACE_WARMUP; trace++) {
            guard += loopThread.getStackTrace().length;
        }

        // The median, so that a machine which takes the processor away for a while in the middle of the
        // readings changes a few of them and not the answer.
        final long[] elapsedNanos = new long[TRACES];
        int frames = 0;
        for (int trace = 0; trace < TRACES; trace++) {
            final long started = System.nanoTime();
            frames = loopThread.getStackTrace().length;
            elapsedNanos[trace] = System.nanoTime() - started;
        }
        Arrays.sort(elapsedNanos);

        final double millisPerTrace = elapsedNanos[TRACES / 2] / 1_000_000.0d;
        System.out.printf("Thread.getStackTrace on an event loop thread: %.4f ms a trace over %d frames%n",
                millisPerTrace, frames);

        assertThat(frames)
                .as("an empty trace would make the timing above a measurement of nothing")
                .isPositive();
        assertThat(millisPerTrace)
                .as("the one genuinely expensive thing the detector does is bounded to once per stuck "
                        + "episode per loop, and this is what says that bound is worth having rather "
                        + "than that the operation is free")
                .isLessThan(A_SAFEPOINT_AND_SLACK_MILLIS);
    }

    private static void watchAndRelease(final @NotNull BlockedLoopDetector detector,
                                        final @NotNull EventLoop loop,
                                        final int count) {
        for (int connection = 0; connection < count; connection++) {
            final BlockedLoopDetector.Watch watch = detector.watch(loop);
            handed = watch;
            watch.release();
        }
        guard++;
    }

    private <T> T onTheLoop(final @NotNull EventLoop loop, final @NotNull Callable<T> work) throws Exception {
        return loop.submit(work).get();
    }

    private static @NotNull Map<String, Long> allocatedPerThread(final @NotNull Path recorded,
                                                                 final @NotNull String @NotNull ... required)
            throws Exception {
        final Map<String, long[]> range = new LinkedHashMap<>();
        try (RecordingFile file = new RecordingFile(recorded)) {
            while (file.hasMoreEvents()) {
                final RecordedEvent event = file.readEvent();
                if (!"jdk.ThreadAllocationStatistics".equals(event.getEventType().getName())
                        || event.getThread("thread") == null) {
                    continue;
                }
                final String name = event.getThread("thread").getJavaName();
                final long value = event.getLong("allocated");
                range.compute(name, (ignored, seen) -> seen == null
                        ? new long[]{value, value, 1L}
                        : new long[]{Math.min(seen[0], value), Math.max(seen[1], value), seen[2] + 1L});
            }
        }
        final Map<String, Long> allocated = new LinkedHashMap<>();
        range.forEach((name, seen) -> {
            if (seen[2] > 1L) {
                allocated.put(name, seen[1] - seen[0]);
            }
        });
        assertThat(allocated)
                .as("the counter has to have been sampled on both sides of each reading for any delta "
                        + "to mean anything")
                .containsKeys(required);
        return allocated;
    }

    private static void sleepSoThatTheCounterIsSampledOnBothSidesOfTheWork() {
        try {
            Thread.sleep(500);
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("The measurement thread was interrupted.", interrupted);
        }
    }
}
