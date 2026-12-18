package de.splatgames.aether.connex.core.internal;

import com.example.slow.BlockingSocketRead;
import com.example.slow.BlockingWork;
import com.example.slow.MovingBlockage;
import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import io.netty.channel.EventLoop;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.nio.NioIoHandler;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// Real threads throughout: EmbeddedChannel runs everything on the calling thread, so a loop that is
// blocked and a watcher that notices cannot both exist in it.
class BlockedLoopDetectorTest {

    // Long enough that a collection pause or a scheduler hiccup on a loaded machine does not read as
    // a blocked loop in the idle arm, short enough that the blocked arm reports well inside the block.
    private static final long DEADLINE_MILLIS = 500L;

    // For the tests that expect silence. Comfortably more than the two deadlines it can take to
    // notice: the canary outstanding when the block starts is submitted at most one deadline earlier,
    // and it is reported one deadline later. A test that expects a report blocks until it has one
    // instead, because how long a busy machine needs to write it is not the detector's property.
    private static final long BLOCK_MILLIS = 2_000L;

    private static final long IDLE_OBSERVATION_MILLIS = 2_500L;

    // The watcher probes twice a deadline, so five deadlines of idleness are about ten canaries. The
    // floor is a third of that, because what it has to rule out is a mechanism that never ran rather
    // than one that ran a little less often than a loaded machine allowed.
    private static final int EXPECTED_IDLE_CANARY_RUNS = 3;

    private static final long WAIT_MILLIS = 120_000L;

    private static final int WAIT_SECONDS = 120;

    // Shorter than one deadline, so the canary that is outstanding when it starts can be overdue at
    // one sample at most: the second sample is half a deadline later and the loop is running again
    // by then.
    private static final long SHORT_BLOCK_MILLIS = 800L;

    // How long the loop stays blocked after the report. Three times the shipped deadline is the room a
    // second line would need if a stuck episode were ever worth more than one - so the count below
    // says something rather than running out of block to be written in.
    private static final long BLOCKED_AFTER_THE_REPORT_MILLIS = 3_000L;

    private static final long AFTER_THE_LONG_BLOCK_MILLIS = 1_500L;

    // A backlog the loop keeps up with: four hundred tasks of ten milliseconds, never more than a
    // handful of them queued at once, so the queue is always tens of milliseconds deep and never the
    // deadline's worth that would read as a loop which has stopped.
    private static final int BUSY_ROUNDS = 100;

    private static final int BUSY_TASKS_PER_ROUND = 4;

    private static final long BUSY_TASK_MILLIS = 10L;

    // The same four seconds of work handed over in one go instead: the queue is then four seconds
    // deep, the canary behind it waits all of that, and only the frames deciding it keep the loop
    // from being reported.
    //
    // Four thousand tasks of one millisecond rather than four hundred of ten, and the difference is
    // the whole of this fixture's stability. What has to hold is that two samples a quarter of a
    // second apart land in different steps, and a step is an eighth of a second; a single task that
    // overruns far enough to span a whole step puts both samples in the same frame and the detector
    // then reports, correctly, a loop the test meant to be moving. At ten milliseconds that needs a
    // twelvefold overrun, which a machine running three other builds produces - it did, on
    // 2026-09-08, and that is why this row exists. At one millisecond it needs a hundred and
    // twentyfold. The premise is arranged rather than assumed, by making the margin large enough
    // that arranging it is what the numbers do.
    private static final int BACKLOG_TASKS = 4000;

    private static final long BACKLOG_TASK_MILLIS = 1L;

    // How many times the moving-backlog test may try to arrange a drain the canary never interrupts
    // before it treats the failure as the detector's rather than the machine's.
    private static final int ARRANGEMENT_ATTEMPTS = 5;

    // A quarter of the deadline, which is half of how often the detector samples: see MovingBlockage
    // for why the step has to be shorter than the interval that samples it.
    private static final long STEP_MILLIS = DEADLINE_MILLIS / 4L;

    // Long enough that the whole of the block below happens inside it, so that isShutdown() is what
    // decides the loop's fate and not the shutdown having finished.
    private static final long QUIET_PERIOD_SECONDS = 2L;

    private static final long SHUTDOWN_TIMEOUT_SECONDS = 15L;

    private EventLoopGroup loops;

    @BeforeEach
    void startEventLoops() {
        this.loops = new MultiThreadIoEventLoopGroup(2, NioIoHandler.newFactory());
    }

    // The budget is one window for the whole JVM, so a test that spends it would otherwise be a test
    // the next one in this fork finds already empty - and the clock it is read against has to go back
    // to the real one whether the test that replaced it passed or not.
    @AfterEach
    void stopEventLoopsAndGiveTheBudgetBack() throws InterruptedException {
        this.loops.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
        BlockedLoopDetector.clock = System::nanoTime;
        BlockedLoopDetector.resetProcessWideBudgetForTests();
    }

    @Test
    void theProcessWideBudgetIsSpentByEveryLoopReportingTogetherRatherThanOneEach() {
        final AtomicLong fakeNanos = new AtomicLong();
        BlockedLoopDetector.clock = fakeNanos::get;
        BlockedLoopDetector.resetProcessWideBudgetForTests();

        int taken = 0;
        for (int attempt = 0; attempt < 2 * BlockedLoopDetector.LINES_PER_SECOND; attempt++) {
            if (BlockedLoopDetector.acquireProcessWideBudget()) {
                taken++;
            }
        }

        assertThat(taken)
                .as("the depth of a loop's queue is peer-controlled, so a connection shaping its "
                        + "traffic to make an ordinary backlog look stuck once a deadline - against "
                        + "many loops at once - costs one budget between them and not one each")
                .isEqualTo(BlockedLoopDetector.LINES_PER_SECOND);
    }

    @Test
    void aLoopThatStopsRunningItsTasksIsNotReportedWhenTheProcessWideBudgetIsAlreadySpent()
            throws Exception {
        final AtomicLong fakeNanos = new AtomicLong();
        BlockedLoopDetector.clock = fakeNanos::get;
        BlockedLoopDetector.resetProcessWideBudgetForTests();
        for (int line = 0; line < BlockedLoopDetector.LINES_PER_SECOND; line++) {
            BlockedLoopDetector.acquireProcessWideBudget();
        }
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                loop.execute(() -> BlockingWork.holdTheEventLoopFor(BLOCK_MILLIS));
                Thread.sleep(BLOCK_MILLIS);
                written = logs.written();
            } finally {
                watch.release();
            }
        }

        assertThat(written)
                .as("the same block that is reported once above is not reported at all while this "
                        + "second's budget is gone, which is the whole of what the budget is for - a "
                        + "peer driving many loops into looking stuck at once pays one allowance")
                .isZero();
    }

    @Test
    void theProcessWideBudgetRefillsOnceItsWindowHasPassed() {
        final AtomicLong fakeNanos = new AtomicLong();
        BlockedLoopDetector.clock = fakeNanos::get;
        BlockedLoopDetector.resetProcessWideBudgetForTests();
        for (int line = 0; line < BlockedLoopDetector.LINES_PER_SECOND; line++) {
            BlockedLoopDetector.acquireProcessWideBudget();
        }

        assertThat(BlockedLoopDetector.acquireProcessWideBudget())
                .as("this window's allowance is gone")
                .isFalse();

        fakeNanos.addAndGet(TimeUnit.SECONDS.toNanos(1L));

        int takenInTheNextWindow = 0;
        for (int attempt = 0; attempt < 2 * BlockedLoopDetector.LINES_PER_SECOND; attempt++) {
            if (BlockedLoopDetector.acquireProcessWideBudget()) {
                takenInTheNextWindow++;
            }
        }

        assertThat(takenInTheNextWindow)
                .as("and the next second is worth the same allowance again, rather than the budget "
                        + "being a count a process spends once and never gets back")
                .isEqualTo(BlockedLoopDetector.LINES_PER_SECOND);
    }

    @Test
    void reportingAfterRefusesADeadlineThatIsNotGreaterThanZero() {
        assertThatThrownBy(() -> BlockedLoopDetector.reportingAfter(0L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be greater than zero, but was 0");
    }

    @Test
    void watchIsRefusedFromAThreadThatIsNotTheLoopBeingWatched() {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);

        assertThatThrownBy(() -> detector.watch(this.loops.next()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("A loop is watched from its own thread");
    }

    @Test
    void watchIsRefusedFromTheWrongThreadEvenWhenNobodyIsListening() {
        assertThatThrownBy(() -> BlockedLoopDetector.disabled().watch(this.loops.next()))
                .as("a call made from the wrong thread must not become legal because a diagnostic "
                        + "was switched off")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("A loop is watched from its own thread");
    }

    @Test
    void theDetectorIsOffUntilItsOwnLoggerIsTurnedUp() {
        assertThat(BlockedLoopDetector.forThisJvm().isEnabled())
                .as("a watch costs a task per loop per deadline and a task submitted to a parked "
                        + "loop wakes it, so nothing watches until an operator asks for it")
                .isFalse();

        try (RecordedLogs listening = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            assertThat(BlockedLoopDetector.forThisJvm().isEnabled())
                    .as("and the answer is read again for every connection, so turning the logger up "
                            + "takes effect on the next one rather than on the next restart")
                    .isTrue();
            assertThat(listening.written()).isZero();
        }
    }

    @Test
    void aLoopThatStopsRunningItsTasksIsReportedWithTheFrameItStoppedIn() throws Exception {
        final CountDownLatch released = new CountDownLatch(1);
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final String loopThread = nameOf(loop);
        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                loop.execute(() -> BlockingWork.holdTheEventLoopUntil(released));
                lines = awaitOneLine(logs);
            } finally {
                released.countDown();
                watch.release();
            }
        }

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("the line names the loop that stopped answering and how long it has been silent")
                .contains("The event loop " + loopThread + " has not run a task handed to it")
                .contains(" ms ago, so every connection on that loop is waiting.");
        assertThat(lines.getFirst())
                .as("and it names the application's own frame rather than whatever the JDK was doing "
                        + "at the instant the trace was taken, which is the whole of what makes the "
                        + "report worth reading")
                .contains("It is blocked in com.example.slow.BlockingWork.holdTheEventLoopUntil(BlockingWork.java:");
        assertThat(lines.getFirst())
                .as("the frames themselves are carried too, so a reader sees what called the frame "
                        + "that was named")
                .contains("\n\tat java.base/java.lang.Thread.sleep");
    }

    @Test
    void theReportArrivesWhileTheLoopIsStillBlockedSoNoPartOfItRanOnThatLoop() throws Exception {
        final CountDownLatch released = new CountDownLatch(1);
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final AtomicBoolean loopRanAgain = new AtomicBoolean();
        final boolean stillBlockedWhenTheLineExisted;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                loop.execute(() -> {
                    BlockingWork.holdTheEventLoopUntil(released);
                    loopRanAgain.set(true);
                });
                awaitOneLine(logs);
                stillBlockedWhenTheLineExisted = !loopRanAgain.get();
            } finally {
                released.countDown();
                watch.release();
            }
        }

        assertThat(stillBlockedWhenTheLineExisted)
                .as("the loop had not resumed at the instant the report existed, so nothing that "
                        + "produced it - the timing, the stack trace or the line - can have run there")
                .isTrue();
    }

    @Test
    void theWatchingIsDoneByADaemonThreadOfItsOwnAndNotByAnyLoopItWatches() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final String loopThread = nameOf(loop);
        final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
        try {
            final Map<Thread, StackTraceElement[]> threads = Thread.getAllStackTraces();
            final List<Thread> watchers = threads.keySet().stream()
                    .filter(thread -> thread.getName().startsWith("connex-blocked-loop-detector-"))
                    .toList();

            assertThat(watchers).isNotEmpty();
            assertThat(watchers).allSatisfy(watcher -> {
                assertThat(watcher.getName()).isNotEqualTo(loopThread);
                assertThat(watcher.isDaemon())
                        .as("a watch nobody released must not be what keeps a JVM from exiting")
                        .isTrue();
            });
        } finally {
            watch.release();
        }
    }

    // Rests on the same family of timing assumption the moving-backlog test below arranges rather
    // than assumes, and is named here because the row that fixed that one asked for the others to
    // be. This one and aLoopDrainingABacklogItKeepsUpWithIsNotReported both require the canary to
    // have run at least EXPECTED_IDLE_CANARY_RUNS times, which is a floor rather than an exact
    // count - a busy machine makes a loop's canary run less often, never more, so the direction the
    // load pushes is the direction the assertion already tolerates, and neither has been seen to
    // fail under the load that broke the moving-backlog test. That is why they are named rather than
    // rebuilt: the assumption is the same, the exposure is not.
    @Test
    void anIdleLoopIsNotReportedOverTheSameIntervalThatCatchesABlockedOne() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final int written;
        final int canaryRuns;
        final int watchedLoops;
        final boolean watcherAlive;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                Thread.sleep(IDLE_OBSERVATION_MILLIS);
                awaitTheExpectedCanaryRuns(detector, loop);
                written = logs.written();
                canaryRuns = detector.canaryRunsForTests(loop);
                watchedLoops = detector.watchedLoopCount();
                watcherAlive = detector.watcherIsAliveForTests();
            } finally {
                watch.release();
            }
        }

        assertThat(canaryRuns)
                .as("a loop with nothing to do is parked in its selector, and a task submitted to it "
                        + "wakes it however long it has been there - so this many deadlines of doing "
                        + "nothing are this many canaries that each ran at once, and a reading of "
                        + "zero would mean the silence below was a mechanism that never ran")
                .isGreaterThanOrEqualTo(EXPECTED_IDLE_CANARY_RUNS);
        assertThat(watchedLoops)
                .as("and the loop was still registered the whole time, rather than quietly forgotten")
                .isOne();
        assertThat(watcherAlive)
                .as("by a watcher that was still running, rather than one that died on its first pass")
                .isTrue();
        assertThat(written).isZero();
    }

    @Test
    void aLoopSharedByTwoConnectionsStaysWatchedUntilBothSharesAreReleased() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final BlockedLoopDetector.Watch first = watchFrom(detector, loop);
        final BlockedLoopDetector.Watch second = watchFrom(detector, loop);

        assertThat(detector.watchedLoopCount())
                .as("one loop hosting two connections is one watch and one canary, not two of each")
                .isOne();

        first.release();
        assertThat(detector.watchedLoopCount())
                .as("the connection that is left still needs the loop it runs on watched")
                .isOne();

        second.release();
        assertThat(detector.watchedLoopCount()).isZero();
    }

    @Test
    void releasingOneShareTwiceGivesBackOnlyThatShare() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final BlockedLoopDetector.Watch uninstalled = watchFrom(detector, loop);
        final BlockedLoopDetector.Watch stillRunning = watchFrom(detector, loop);

        uninstalled.release();
        uninstalled.release();

        assertThat(detector.watchedLoopCount())
                .as("an uninstall and a channel close both give the same share back, and the second "
                        + "of them must not take the other connection's with it")
                .isOne();
        stillRunning.release();
    }

    @Test
    void aLoopNobodyWatchesAnyMoreIsNotReportedWhenItBlocks() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            watchFrom(detector, loop).release();
            loop.execute(() -> BlockingWork.holdTheEventLoopFor(BLOCK_MILLIS));
            Thread.sleep(BLOCK_MILLIS - DEADLINE_MILLIS);
            written = logs.written();
        }

        assertThat(written)
                .as("the watch ended with the connection that asked for it, so the loop it ran on is "
                        + "nobody's business afterwards")
                .isZero();
    }

    @Test
    void aLoopThatHasShutDownStopsBeingWatchedRatherThanReportedForever() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoopGroup ending = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            watchFrom(detector, ending.next());
            ending.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
            awaitNoLoopsWatched(detector);
            written = logs.written();
        }

        assertThat(detector.watchedLoopCount())
                .as("a loop that will never run another task would otherwise be probed for as long as "
                        + "the process lives, and reported as blocked one deadline after it stopped")
                .isZero();
        assertThat(written).isZero();
    }

    @Test
    void aDisabledDetectorWatchesNothingAndReportsNothing() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.disabled();
        final EventLoop loop = this.loops.next();
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                loop.execute(() -> BlockingWork.holdTheEventLoopFor(BLOCK_MILLIS));
                Thread.sleep(BLOCK_MILLIS - DEADLINE_MILLIS);
                written = logs.written();
            } finally {
                watch.release();
            }
        }

        assertThat(detector.isEnabled()).isFalse();
        assertThat(detector.watchedLoopCount())
                .as("a disabled detector holds no registry entry, so it starts no thread and submits "
                        + "no task to a loop that could have been parked")
                .isZero();
        assertThat(written).isZero();
    }

    @Test
    void aWatchOnALoopNobodyIsListeningAboutStopsWakingIt() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final int canaryRunsWhileListening;
        final int canaryRunsAfterwards;
        final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
        try {
            try (RecordedLogs listening = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
                Thread.sleep(IDLE_OBSERVATION_MILLIS);
                awaitTheExpectedCanaryRuns(detector, loop);
            }
            // The capture is closed, so the detector's own logger answers false from here on, exactly
            // as it does when an operator turns the level back down on a watch already running. A canary
            // the watcher was just submitting may still run, so the count is read one deadline later.
            Thread.sleep(DEADLINE_MILLIS);
            canaryRunsWhileListening = detector.canaryRunsForTests(loop);
            Thread.sleep(IDLE_OBSERVATION_MILLIS);
            canaryRunsAfterwards = detector.canaryRunsForTests(loop);
        } finally {
            watch.release();
        }

        assertThat(canaryRunsWhileListening).isGreaterThanOrEqualTo(EXPECTED_IDLE_CANARY_RUNS);
        assertThat(canaryRunsAfterwards)
                .as("a canary is a wake-up to whatever loop it is sent to, and a diagnostic nobody is "
                        + "reading must not be what keeps a loop from ever parking - so turning the "
                        + "logger down stops the submitting and not only the writing")
                .isEqualTo(canaryRunsWhileListening);
    }

    @Test
    void aLoopDrainingABacklogItKeepsUpWithIsNotReported() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final int written;
        final int canaryRuns;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                for (int round = 0; round < BUSY_ROUNDS; round++) {
                    for (int task = 0; task < BUSY_TASKS_PER_ROUND - 1; task++) {
                        loop.execute(() -> BlockingWork.holdTheEventLoopFor(BUSY_TASK_MILLIS));
                    }
                    loop.submit(() -> BlockingWork.holdTheEventLoopFor(BUSY_TASK_MILLIS))
                            .get(WAIT_SECONDS, TimeUnit.SECONDS);
                }
                written = logs.written();
                canaryRuns = detector.canaryRunsForTests(loop);
            } finally {
                watch.release();
            }
        }

        assertThat(written)
                .as("four seconds of work the loop got through a handful of tasks at a time is a loop "
                        + "that is busy and keeping up, and reporting that would make the detector "
                        + "cry blocked at every deployment under load")
                .isZero();
        assertThat(canaryRuns)
                .as("and the canary ran throughout, so the silence above is the detector deciding "
                        + "rather than the detector missing")
                .isGreaterThanOrEqualTo(EXPECTED_IDLE_CANARY_RUNS);
    }

    // The premise is arranged rather than assumed, and that is what the loop below is for. What has
    // to hold is that the canary never ran while the queue drained - only then was every sample of
    // this loop an overdue one, and only then does the silence mean the frames decided it. On a busy
    // machine the loop can be descheduled long enough for the canary to slip in, and the premise
    // simply did not hold that time: measured under load equal to the processor count, one run in
    // three. Asserting it anyway makes a test that fails for a reason that is not the detector.
    //
    // So the arrangement is attempted until it holds, and the test fails only if it cannot be
    // arranged at all - which is a real finding about the detector rather than about the machine.
    // The property itself is asserted exactly once, on the attempt that arranged it.
    @Test
    void aBacklogThatKeepsMovingThroughItsOwnFramesIsNotReportedHoweverLongTheCanaryWaits()
            throws Exception {
        for (int attempt = 1; attempt <= ARRANGEMENT_ATTEMPTS; attempt++) {
            if (theBacklogDrainedWithoutTheCanaryEverRunning(attempt == ARRANGEMENT_ATTEMPTS)) {
                return;
            }
        }
    }

    private boolean theBacklogDrainedWithoutTheCanaryEverRunning(final boolean lastAttempt)
            throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final List<String> lines;
        final int canaryRunsBefore;
        final int canaryRuns;
        final boolean watcherAlive;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                // Handed over in one go rather than paced, so the canary submitted behind them waits
                // the whole four seconds and every sample of this loop is overdue. Queued from the
                // loop's own thread, with the two readings queued from there too, so that they have
                // the whole backlog between them and nothing else: a reading taken from the test
                // thread instead would be one the watcher could slip a canary in front of while that
                // thread was waking up.
                final AtomicInteger before = new AtomicInteger();
                final AtomicInteger after = new AtomicInteger();
                final CountDownLatch drained = new CountDownLatch(1);
                loop.execute(() -> {
                    final long startedAt = System.currentTimeMillis();
                    for (int task = 0; task < BACKLOG_TASKS; task++) {
                        loop.execute(() -> MovingBlockage.workForOneStep(startedAt, STEP_MILLIS,
                                BACKLOG_TASK_MILLIS));
                    }
                    before.set(detector.canaryRunsForTests(loop));
                    loop.execute(() -> {
                        after.set(detector.canaryRunsForTests(loop));
                        drained.countDown();
                    });
                });
                assertThat(drained.await(WAIT_SECONDS, TimeUnit.SECONDS))
                        .as("the backlog has to have drained for any of this to mean anything")
                        .isTrue();
                canaryRunsBefore = before.get();
                canaryRuns = after.get();
                lines = logs.messages();
                watcherAlive = detector.watcherIsAliveForTests();
            } finally {
                watch.release();
            }
        }

        if (canaryRuns != canaryRunsBefore) {
            assertThat(lastAttempt)
                    .as("the canary ran while the queue drained on every one of "
                            + ARRANGEMENT_ATTEMPTS + " attempts, so this loop was never continuously "
                            + "overdue and the arrangement this test needs could not be made. That is "
                            + "about the detector or about a machine too busy to run this test at "
                            + "all, and either way it must not read as the frames having decided "
                            + "anything")
                    .isFalse();
            return false;
        }

        assertThat(lines)
                .as("eight deadlines of a canary going unrun, and no report: a single overdue sample "
                        + "is the trace of whichever task happened to be running at that instant, and "
                        + "a loop working through a queue names a different frame at the next one - "
                        + "which is the whole reason a report waits for two samples that agree")
                .isEmpty();
        assertThat(watcherAlive).isTrue();
        return true;
    }

    @Test
    void aBlockShorterThanTheShippedDeadlineIsNotReported() throws Exception {
        final BlockedLoopDetector detector =
                BlockedLoopDetector.reportingAfter(BlockedLoopDetector.DEFAULT_DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final int written;
        final int canaryRuns;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                loop.execute(() -> BlockingWork.holdTheEventLoopFor(SHORT_BLOCK_MILLIS));
                Thread.sleep(SHORT_BLOCK_MILLIS + 2L * BlockedLoopDetector.DEFAULT_DEADLINE_MILLIS);
                written = logs.written();
                canaryRuns = detector.canaryRunsForTests(loop);
            } finally {
                watch.release();
            }
        }

        assertThat(written)
                .as("a report costs two overdue samples half a deadline apart, and a block this much "
                        + "shorter than the deadline cannot produce a second one - which is what the "
                        + "class documentation's own latency section says and is why the shipped "
                        + "deadline is a second rather than the tens of milliseconds a scheduler "
                        + "hiccup already costs")
                .isZero();
        assertThat(canaryRuns).isPositive();
    }

    @Test
    void aReportOfALongBlockArrivesOnceAndNoSoonerThanAWholeDeadlineAfterItBegan() throws Exception {
        final CountDownLatch released = new CountDownLatch(1);
        final BlockedLoopDetector detector =
                BlockedLoopDetector.reportingAfter(BlockedLoopDetector.DEFAULT_DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final AtomicLong blockBeganAt = new AtomicLong();
        final long reportedAt;
        final int written;
        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                loop.execute(() -> {
                    blockBeganAt.set(System.nanoTime());
                    BlockingWork.holdTheEventLoopUntil(released);
                });
                lines = awaitOneLine(logs);
                reportedAt = System.nanoTime();
                Thread.sleep(BLOCKED_AFTER_THE_REPORT_MILLIS);
                released.countDown();
                Thread.sleep(AFTER_THE_LONG_BLOCK_MILLIS);
                written = logs.written();
            } finally {
                released.countDown();
                watch.release();
            }
        }

        assertThat(lines).hasSize(1);
        assertThat(TimeUnit.NANOSECONDS.toMillis(reportedAt - blockBeganAt.get()))
                .as("a canary that has been outstanding for less than the deadline is never sampled "
                        + "at all, so no report can exist before a whole deadline has passed however "
                        + "the probes happen to line up against the block")
                .isGreaterThanOrEqualTo(BlockedLoopDetector.DEFAULT_DEADLINE_MILLIS);
        assertThat(written)
                .as("one line per stuck episode: the loop stayed blocked for three more deadlines after "
                        + "the report, and a detector that said so again every deadline would bury "
                        + "the one line that mattered")
                .isOne();
    }

    @Test
    void aLoopBlockedThroughALongGracefulShutdownQuietPeriodIsStillReported() throws Exception {
        final CountDownLatch released = new CountDownLatch(1);
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoopGroup ending = new MultiThreadIoEventLoopGroup(1, NioIoHandler.newFactory());
        final EventLoop loop = ending.next();
        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                loop.execute(() -> BlockingWork.holdTheEventLoopUntil(released));
                ending.shutdownGracefully(QUIET_PERIOD_SECONDS, SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                lines = awaitOneLine(logs);
            } finally {
                released.countDown();
                watch.release();
            }
        } finally {
            ending.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS)
                    .await(WAIT_SECONDS + SHUTDOWN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("a loop that has been asked to shut down gracefully is still running its quiet "
                        + "period out, and a handler blocking through that period is exactly the "
                        + "thing that keeps the shutdown from ever finishing")
                .contains("It is blocked in com.example.slow.BlockingWork.holdTheEventLoopUntil(BlockingWork.java:");
    }

    @Test
    void aLoopBlockedInSocketReadIsReportedWithTheApplicationFrameThatReachedTheJdk() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final List<String> lines;
        try (ServerSocket listening = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
             Socket sending = new Socket(InetAddress.getLoopbackAddress(), listening.getLocalPort());
             Socket waiting = listening.accept();
             RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                loop.execute(() -> BlockingSocketRead.readUntilTheOtherEndSendsSomething(waiting));
                lines = awaitOneLine(logs);
            } finally {
                sending.getOutputStream().write(1);
                sending.getOutputStream().flush();
                watch.release();
            }
        }

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("a handler that blocks does it in socket IO far more often than in a sleep, and "
                        + "the wait lands inside the JDK's own packages - so the report has to name "
                        + "the application frame that reached them rather than the poll it is sitting "
                        + "in")
                .contains("It is blocked in com.example.slow.BlockingSocketRead"
                        + ".readUntilTheOtherEndSendsSomething(BlockingSocketRead.java:");
        assertThat(topFrameOf(lines.getFirst()))
                .as("and the frame it walked past to get there is the JDK's own implementation, "
                        + "under sun. or jdk. rather than under java., which is the half of the "
                        + "filter a sleeping fixture never reaches")
                .matches("java\\.base/(sun|jdk)\\..*");
    }

    @Test
    void aLoopWithNoFrameOfItsOwnApplicationIsReportedWithWhatItIsActuallyDoing() throws Exception {
        final CountDownLatch released = new CountDownLatch(1);
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop loop = this.loops.next();
        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, loop);
            try {
                // Submitted from this class, whose package is the framework's own, so every frame on
                // the loop's stack belongs to the framework, to Netty or to the platform and the
                // filter has no application frame left to name.
                loop.execute(() -> sleepInsideTheFrameworksOwnPackageUntil(released));
                lines = awaitOneLine(logs);
            } finally {
                released.countDown();
                watch.release();
            }
        }

        assertThat(lines).hasSize(1);
        assertThat(lines.getFirst())
                .as("a loop stuck inside the transport or the platform has no application frame to "
                        + "name, and what it is actually doing is the next most useful thing to say")
                .contains("It is blocked in java.base/java.lang.Thread.sleep");
        assertThat(topFrameOf(lines.getFirst()))
                .as("which is the top of the stack itself rather than a frame chosen from further "
                        + "down it")
                .startsWith("java.base/java.lang.Thread.sleep");
    }

    @Test
    void aLoopWhoseQueueHasNoRoomForTheCanaryStaysWatchedAndIsStillReported() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop full = loopAnswering(this.loops.next(), "execute", () -> {
            throw new RejectedExecutionException("event executor terminated");
        });
        final List<String> lines;
        final int watchedLoops;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch watch = watchFrom(detector, full);
            try {
                lines = awaitOneLine(logs);
                watchedLoops = detector.watchedLoopCount();
            } finally {
                watch.release();
            }
        }

        assertThat(watchedLoops)
                .as("a queue with no room left rejects a canary exactly as a loop that has gone does, "
                        + "and inferring the loop is gone from that would leave a live loop unwatched "
                        + "for the rest of the process")
                .isOne();
        assertThat(lines).isNotEmpty();
        assertThat(lines.getFirst())
                .as("and the deadline is measured from the first rejection, so a queue that stays "
                        + "full for as long as a stuck handler would is reported the same way")
                .contains("has not run a task handed to it");
    }

    @Test
    void aShareOfAWatchThatHasSinceEndedDoesNotGiveBackASuccessorsShare() throws Exception {
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final AtomicBoolean shutDownOnce = new AtomicBoolean(true);
        final EventLoop briefly = loopAnswering(this.loops.next(), "isShutdown",
                () -> shutDownOnce.compareAndSet(true, false));

        final BlockedLoopDetector.Watch forgotten = watchFrom(detector, briefly);
        awaitNoLoopsWatched(detector);
        assertThat(detector.watchedLoopCount())
                .as("the first probe found the loop shut down and stopped watching it, which is what "
                        + "leaves the handle below pointing at an episode that has ended")
                .isZero();

        final BlockedLoopDetector.Watch successor = watchFrom(detector, briefly);
        forgotten.release();

        assertThat(detector.watchedLoopCount())
                .as("a handle from an episode that is over must not take a later connection's share "
                        + "of the same loop with it, or one uninstall would silently stop a watch "
                        + "somebody else is relying on")
                .isOne();
        successor.release();
        assertThat(detector.watchedLoopCount()).isZero();
    }

    @Test
    void aLoopWhoseExecutorThrowsDoesNotStopAnotherLoopFromBeingReported() throws Exception {
        final CountDownLatch released = new CountDownLatch(1);
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop throwing = loopAnswering(this.loops.next(), "execute", () -> {
            throw new IllegalStateException("this executor refuses work in a way nobody anticipated");
        });
        final EventLoop healthy = this.loops.next();
        final String healthyThread = nameOf(healthy);
        final List<String> lines;
        final boolean watcherAlive;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch refusing = watchFrom(detector, throwing);
            final BlockedLoopDetector.Watch watched = watchFrom(detector, healthy);
            try {
                healthy.execute(() -> BlockingWork.holdTheEventLoopUntil(released));
                lines = awaitALineAbout(logs, healthyThread);
                watcherAlive = detector.watcherIsAliveForTests();
            } finally {
                released.countDown();
                watched.release();
                refusing.release();
            }
        }

        assertThat(watcherAlive)
                .as("one watcher thread serves every loop in the process, so a submission that throws "
                        + "something nobody anticipated must not be what leaves every other loop "
                        + "probed by nobody for the rest of it")
                .isTrue();
        assertThat(lines)
                .as("and the loop that really was blocked is still reported, by name")
                .anyMatch(line -> line.contains("The event loop " + healthyThread + " has not run"));
    }

    @Test
    void aProbeThatThrowsIsRetriedRatherThanEndingTheWatcherThread() throws Exception {
        final CountDownLatch released = new CountDownLatch(1);
        final BlockedLoopDetector detector = BlockedLoopDetector.reportingAfter(DEADLINE_MILLIS);
        final EventLoop unaskable = loopAnswering(this.loops.next(), "isShutdown", () -> {
            throw new IllegalStateException("this loop cannot say whether it has shut down");
        });
        final EventLoop healthy = this.loops.next();
        final String healthyThread = nameOf(healthy);
        final List<String> lines;
        final boolean watcherAlive;
        try (RecordedLogs logs = RecordedLogs.capturing(BlockedLoopDetector.class, Level.TRACE)) {
            final BlockedLoopDetector.Watch failing = watchFrom(detector, unaskable);
            final BlockedLoopDetector.Watch watched = watchFrom(detector, healthy);
            try {
                healthy.execute(() -> BlockingWork.holdTheEventLoopUntil(released));
                lines = awaitALineAbout(logs, healthyThread);
                watcherAlive = detector.watcherIsAliveForTests();
            } finally {
                released.countDown();
                watched.release();
                failing.release();
            }
        }

        assertThat(lines)
                .as("a probe that threw is said so once and retried at the next deadline, rather "
                        + "than unwinding the one thread every watched loop depends on")
                .anyMatch(line -> line.contains("A probe of the event loop ")
                        && line.contains("failed and will be retried at the next deadline."));
        assertThat(watcherAlive).isTrue();
        assertThat(lines)
                .anyMatch(line -> line.contains("The event loop " + healthyThread + " has not run"));
    }

    private static void sleepInsideTheFrameworksOwnPackageUntil(final @NotNull CountDownLatch released) {
        while (released.getCount() > 0L) {
            try {
                Thread.sleep(20L);
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    // Netty has no decorator for an event loop and nothing here may add a mocking library to the
    // build, so one method of a real loop is answered differently and every other call goes straight
    // through: what these tests need is a loop that refuses work or cannot say whether it has shut
    // down, while still being a running loop with a thread of its own to read a stack trace off.
    private static @NotNull EventLoop loopAnswering(final @NotNull EventLoop real,
                                                    final @NotNull String method,
                                                    final @NotNull Supplier<Object> answer) {
        return (EventLoop) Proxy.newProxyInstance(EventLoop.class.getClassLoader(),
                new Class<?>[]{EventLoop.class},
                (proxy, invoked, arguments) -> {
                    if (invoked.getName().equals(method)) {
                        return answer.get();
                    }
                    try {
                        return invoked.invoke(real, arguments);
                    } catch (final InvocationTargetException thrownByTheLoop) {
                        throw thrownByTheLoop.getCause();
                    }
                });
    }

    private static @NotNull String topFrameOf(final @NotNull String report) {
        final int firstFrame = report.indexOf("\n\tat ");
        assertThat(firstFrame)
                .as("a report carries the frames of the stack it was taken from")
                .isNotNegative();
        final String fromTheFrame = report.substring(firstFrame + "\n\tat ".length());
        final int endOfLine = fromTheFrame.indexOf('\n');
        return endOfLine < 0 ? fromTheFrame : fromTheFrame.substring(0, endOfLine);
    }

    private static @NotNull BlockedLoopDetector.Watch watchFrom(final @NotNull BlockedLoopDetector detector,
                                                                final @NotNull EventLoop loop) throws Exception {
        return loop.submit(() -> detector.watch(loop)).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static @NotNull String nameOf(final @NotNull EventLoop loop) throws Exception {
        return loop.submit(() -> Thread.currentThread().getName()).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static @NotNull List<String> awaitOneLine(final @NotNull RecordedLogs logs)
            throws InterruptedException {
        final long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            final List<String> messages = logs.messages();
            if (!messages.isEmpty()) {
                return messages;
            }
            Thread.sleep(10L);
        }
        return logs.messages();
    }

    private static @NotNull List<String> awaitALineAbout(final @NotNull RecordedLogs logs,
                                                         final @NotNull String subject)
            throws InterruptedException {
        final long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            final List<String> messages = logs.messages();
            if (messages.stream().anyMatch(message -> message.contains(subject))) {
                return messages;
            }
            Thread.sleep(10L);
        }
        return logs.messages();
    }

    // The watcher runs on time of its own, so a busy machine owes a late canary rather than a missing one.
    private static void awaitTheExpectedCanaryRuns(final @NotNull BlockedLoopDetector detector,
                                                   final @NotNull EventLoop loop) throws InterruptedException {
        final long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline
                && detector.canaryRunsForTests(loop) < EXPECTED_IDLE_CANARY_RUNS) {
            Thread.sleep(10L);
        }
    }

    private static void awaitNoLoopsWatched(final @NotNull BlockedLoopDetector detector)
            throws InterruptedException {
        final long deadline = System.currentTimeMillis() + WAIT_MILLIS;
        while (System.currentTimeMillis() < deadline && detector.watchedLoopCount() > 0) {
            Thread.sleep(10L);
        }
    }
}
