package de.splatgames.aether.connex.core.internal;

import io.netty.channel.EventLoop;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Notices an event loop that has stopped running the work handed to it, and names the frame it is
 * stuck in.
 *
 * <p>A handler runs on the event loop and must not block. One that does stops every connection that
 * loop hosts, not only the connection whose packet it was handling, and the symptom an operator sees
 * is a set of unrelated clients timing out at once. This class turns that into a line naming the
 * thread, how long it has been unresponsive, and the application frame it is sitting in.
 *
 * <h2>How blocked is decided</h2>
 *
 * <p>A canary. A thread of this class's own submits an empty task to each watched loop and times how
 * long it takes to run, checking twice as often as {@link #deadlineMillis()} so that a block only a
 * little longer than the deadline is still caught rather than left to the timing of the next full
 * deadline. The signal is chosen over the obvious alternative - the loop's own pending-task count -
 * because a count cannot tell a loop that is stuck from a loop that is busy and keeping up, and
 * because it is not on the interface this framework programs against.
 *
 * <p>A canary left unrun for a whole deadline is not reported on its own. A loop draining a long but
 * ordinary backlog - busy, progressing, never stuck - leaves the same canary unrun for the same
 * reason a genuinely blocked handler does, and a single stack sample cannot tell the two apart: it is
 * the trace of whichever task happens to be running at the instant the sample was taken, and a
 * draining loop running one task after another can sample as "blocked in X" one moment and still be
 * perfectly healthy. What separates the two is repetition: this class waits for two consecutive
 * overdue samples that name the <em>same</em> frame before it reports anything, which is one more
 * deadline of latency past the first sample and is what makes the report's own claim - "every
 * connection on this loop is waiting" - true rather than merely plausible. Even with that check, a
 * queue that keeps returning to the same call site between two samples purely by chance is still
 * reported the way a genuinely stuck handler is; this class does not claim to tell that case apart
 * from a real block; only to require more than one coincidence before it says so.
 *
 * <p>An idle loop is not a blocked loop and is never reported as one: submitting a task to a Netty
 * event loop wakes its selector however long it has been parked, so the canary of an idle loop runs
 * immediately. What this signal cannot separate from a blocked handler is a loop whose task queue
 * genuinely takes longer than the deadline to drain, and a stop-the-world pause longer than the
 * deadline, which stops the watcher too but not the clock it reads. Both are reported as a blocked
 * loop, and the stack trace in the report is what tells the two apart from the handler that will not
 * return.
 *
 * <p>Because confirmation costs a second sample, the worst case between a handler actually blocking
 * and this class reporting it is close to twice {@link #deadlineMillis()}, not one deadline: the
 * canary outstanding when the block starts may already be up to half a deadline old, the first
 * overdue sample can arrive up to half a deadline after the deadline itself passes, and the
 * confirming sample costs one more half-deadline on top of that. This is stated here rather than left
 * to be measured, because {@link #DEFAULT_DEADLINE_MILLIS}'s own value is chosen against it.
 *
 * <h2>A full queue is not a gone loop</h2>
 *
 * <p>A loop whose own task queue has no room left rejects the canary the same way it rejects
 * everything else submitted to it, which is a live loop that is simply backed up rather than one that
 * has stopped taking work. This class asks the loop directly - {@link EventLoop#isShutdown()} and
 * {@link EventLoop#isTerminated()} - to tell those two apart, rather than inferring the loop is gone
 * from the submission failing, so a loop whose queue is merely full stays watched and is reported the
 * same way a stuck handler would be once the deadline above is passed, and a loop that has actually
 * terminated is forgotten rather than probed for as long as the process lives.
 *
 * <h2>Off unless an operator turns it on</h2>
 *
 * <p>{@link #forThisJvm()} answers with a watching detector only while this class's own logger is
 * enabled at {@code TRACE}, and with {@link #disabled()} otherwise. That is the switch for a
 * connection arriving, asked once per connection rather than once per process, so an operator who
 * turns the logger up gets a watch on the next connection to arrive and one who turns it down again
 * gets no watch on the connection after that. A watch already running answers the same question
 * again on every probe: turning the logger down stops this class from submitting another canary to a
 * loop it is already watching, not only from writing about one, because a canary is a wake-up to
 * whatever loop it is sent to and a diagnostic nobody is reading must not be what keeps a loop from
 * ever parking. Turning the logger back on picks the watch back up from a clean state on the next
 * probe rather than reporting on state left over from before the pause.
 *
 * <h2>What bounds it</h2>
 *
 * <p>One line per stuck episode per loop, and nothing here is per packet - the reports are produced
 * by this class's own thread, at a rate it chooses, on one loop - so the fixed per-connection count a
 * peer-driven path needs has nothing to bound here. What a peer does control is the depth of a
 * loop's own task queue: a connection that alternates flooding a loop and going idle can make an
 * ordinary queue look exactly like a stuck handler once every deadline, and doing that against many
 * loops at once would otherwise cost one safepoint stack trace and about a kilobyte of text per loop
 * per deadline, indefinitely. {@link #LINES_PER_SECOND} is a process-wide budget answering that,
 * spent by every loop's report together rather than by any one loop's own count, the same shape
 * {@link RejectionReporter}'s own budget answers for a different path.
 *
 * <h2>Performance</h2>
 *
 * <p>{@link #watch(EventLoop)} on a disabled detector compares two threads, reads one field and
 * returns a shared handle, allocating nothing. An enabled detector spends one map entry per loop, one
 * handle per connection and one empty task per loop per probe, none of it per packet. Reading
 * another thread's stack trace is a safepoint operation and is the one expensive thing here, which is
 * why it happens at most twice per stuck episode per loop and only after {@link #isReporting()} has
 * answered true. {@code BlockedLoopWatchCostTest} in this module measures both the watch and the
 * trace rather than arguing them.
 *
 * <h2>Thread safety</h2>
 *
 * <p>{@link #watch(EventLoop)} is called on the loop it is asked to watch, which is how the detector
 * learns the thread to read a trace off without racing anything, and it refuses a call from any other
 * thread. Everything after that happens on a daemon thread of this class's own: the deciding, the
 * stack trace and the report never run on a watched loop, which is the only way a report about a
 * thread that is not running could ever be produced. A probe that throws anything at all - including
 * an {@link Error} - is caught and logged rather than left to end this thread, because this class is
 * a static singleton in production and a watcher that dies leaves every loop it was watching probed
 * by nobody for the rest of the process; the thread is restarted by the next {@link #watch(EventLoop)}
 * call regardless of whether that call is for a new loop or one already being watched.
 *
 * {@snippet lang=java :
 * // On the channel's own event loop, where the calling thread is the loop's own thread.
 * BlockedLoopDetector.Watch watch = BlockedLoopDetector.forThisJvm().watch(channel.eventLoop());
 *
 * // Once this connection is over, however it ended. The loop stops being watched when the last
 * // connection on it has released its handle.
 * watch.release();
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.ConnexChannel
 * @since 0.1.0
 */
public final class BlockedLoopDetector {

    /**
     * How long a loop may leave an empty task unrun before it is reported: one second.
     *
     * <p>Below this, a reading says as much about the host as about the handler - a collection pause
     * or a scheduler that gave the thread nothing for a moment both cost tens of milliseconds on a
     * loaded machine. Above it, an operator is waiting on a diagnosis for something that has already
     * stalled every connection on the loop for a whole second, which is far past the point at which
     * a handler was doing something it should not. Read alongside the class documentation's own
     * latency section: the worst case before a report actually appears is close to twice this value,
     * not this value itself.
     */
    public static final long DEFAULT_DEADLINE_MILLIS = 1_000L;

    /**
     * How many lines the process-wide budget allows every second, shared by every loop this JVM is
     * watching together.
     *
     * <p>The queue depth behind a canary is peer-controlled, and a connection shaping its own traffic
     * to make an ordinary backlog look stuck once every deadline is the shape this bounds, the same
     * way {@link RejectionReporter#LINES_PER_SECOND} bounds a different peer-driven path. Twenty is
     * far above what one loop's own stuck episodes are ever worth - one per deadline at most, and a
     * deployment rarely runs more than a handful of loops - so the budget is not spent by normal use,
     * only by many loops reporting at once.
     */
    static final int LINES_PER_SECOND = 20;

    /**
     * The logger an operator turns up to {@code TRACE} to switch this on, named after this class so
     * that the loops can be watched without turning the framework up.
     */
    private static final Logger LOGGER = LoggerFactory.getLogger(BlockedLoopDetector.class);

    /**
     * How many frames of a blocked loop's stack a report carries, the rest counted rather than
     * printed.
     *
     * <p>A Netty read stack is deep and almost all of it is the same pipeline machinery every time.
     * Sixteen frames reach past the handler that blocked into whatever called it, which is what a
     * reader needs, and a line that carried the other forty would be a line nobody reads.
     */
    private static final int FRAMES_REPORTED = 16;

    /**
     * Roughly what one report comes to once the frames are appended, so the text is built into one
     * array rather than into several.
     */
    private static final int TYPICAL_REPORT = 1_024;

    /**
     * Frames below this prefix are this framework carrying a packet to the handler, never the code
     * that blocked.
     */
    private static final String FRAMEWORK_PACKAGE_PREFIX = "de.splatgames.aether.connex.";

    /**
     * Frames below this prefix are the transport running the loop, never the code that blocked.
     */
    private static final String TRANSPORT_PACKAGE_PREFIX = "io.netty.";

    /**
     * Frames below this prefix are the standard library, never the code that blocked.
     */
    private static final String JAVA_PACKAGE_PREFIX = "java.";

    /**
     * Frames below this prefix are the JDK's own implementation, never the code that blocked.
     *
     * <p>Wider than {@code jdk.internal.} on purpose: blocking socket and file IO, {@code SSLSocket},
     * most JDBC drivers and {@code HttpURLConnection} report their wait inside {@code jdk.internal.}
     * itself as often as inside {@code sun.} below, and naming either instead of skipping it would
     * name the JDK's own frame for the single most common real blocking call rather than skipping
     * past it the way a Netty or framework frame already is.
     */
    private static final String JDK_PACKAGE_PREFIX = "jdk.";

    /**
     * Frames below this prefix are the JDK's own implementation under its older package name, never
     * the code that blocked. Blocking socket IO reports its wait as {@code sun.nio.ch.*} and blocking
     * TLS as {@code sun.security.*}, both reachable from entirely ordinary application code.
     */
    private static final String SUN_PACKAGE_PREFIX = "sun.";

    /**
     * The one detector a watch is ever started through in production, built once because its
     * registry of watched loops has to be shared by every connection in the process for a loop to be
     * watched once rather than once per connection.
     */
    private static final BlockedLoopDetector ENABLED = new BlockedLoopDetector(DEFAULT_DEADLINE_MILLIS);

    /**
     * The detector that watches nothing, shared because it holds no state to tell two of them apart.
     */
    private static final BlockedLoopDetector DISABLED = new BlockedLoopDetector(0L);

    /**
     * What a disabled detector hands back, shared so that a watch that will never happen costs no
     * allocation at all.
     */
    private static final Watch NOT_WATCHING = new Watch(null, null, null);

    /**
     * Numbers the watcher threads, so that a thread dump taken while a test holds a detector of its
     * own beside the shared one can tell which thread belongs to which.
     */
    private static final AtomicInteger WORKER_SEQUENCE = new AtomicInteger();

    /**
     * The width of the window {@link #acquireProcessWideBudget()} refills, expressed against
     * {@link #clock} so a test can advance the window without a real second passing.
     */
    private static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(1);

    /**
     * The wall clock {@link #acquireProcessWideBudget()} reads. Package-private so a test can step it
     * by hand instead of sleeping a real second per assertion; production code never assigns it and
     * it is never {@code null} outside a test that forgot to restore it.
     */
    static LongSupplier clock = System::nanoTime;

    /**
     * The process-wide window {@link #acquireProcessWideBudget()} spends from, updated lock-free
     * because every watcher thread in the process can reach it at once - there is normally only one,
     * but nothing here assumes that stays true.
     */
    private static final AtomicReference<Window> PROCESS_WIDE_WINDOW =
            new AtomicReference<>(new Window(clock.getAsLong(), 0));

    /**
     * How long a task may be outstanding before the loop is reported, in nanoseconds, and zero for a
     * detector that watches nothing.
     */
    private final long deadlineNanos;

    /**
     * The same bound in milliseconds, held because a report says how long the loop has been unrun.
     */
    private final long deadlineMillis;

    /**
     * How often the watcher checks every loop it holds, half of {@link #deadlineMillis}: checking at
     * the deadline itself, rather than more often, is what let a block only a little longer than the
     * deadline go unnoticed for as long as another whole deadline.
     */
    private final long probeIntervalMillis;

    /**
     * Every loop being watched, by identity rather than by equality: an event loop is a thread, two
     * of them are never the same loop, and none of Netty's own implementations gives the question a
     * meaning of its own.
     *
     * <p>This map is its own monitor. Every read and every write of it, of the counts inside it and
     * of {@link #worker} happens under that monitor, on a thread that is either a channel's event
     * loop installing or uninstalling, or the watcher itself; none of it is per packet.
     */
    private final Map<EventLoop, WatchedLoop> watched = new IdentityHashMap<>();

    /**
     * The thread doing the watching, started when the first loop is watched and set back to
     * {@code null} by that thread, under a {@code finally}, whenever it stops running for any
     * reason - the registry becoming empty, an interrupt, or a probe that threw. Guarded by
     * {@link #watched}.
     */
    private @Nullable Thread worker;

    /**
     * Holds the deadline and nothing else, because everything per loop arrives later.
     *
     * @param deadlineMillis how long a loop may leave a task unrun before it is reported, or zero
     *                       for the detector that watches nothing
     */
    private BlockedLoopDetector(final long deadlineMillis) {
        this.deadlineMillis = deadlineMillis;
        this.deadlineNanos = TimeUnit.MILLISECONDS.toNanos(deadlineMillis);
        this.probeIntervalMillis = Math.max(1L, deadlineMillis / 2L);
    }

    /**
     * Returns whether a report produced now would actually be written.
     *
     * <p>Asked before a stack trace is read rather than left to the facade, for the reason
     * {@link RejectionReporter#isReporting()} is asked before a line is built there: the facade
     * checks the level inside the call, which is after its arguments have been evaluated, and here
     * the first of those arguments would be a safepoint operation on a foreign thread. Also asked by
     * every probe before it submits another canary, so that turning the logger down stops this class
     * from waking a loop it is watching, not only from writing about one.
     *
     * @return {@code true} if this class's own logger is enabled at {@code TRACE}
     */
    public static boolean isReporting() {
        return LOGGER.isTraceEnabled();
    }

    /**
     * Returns the detector a connection in this process starts its watch through.
     *
     * <p>The watching detector while an operator is listening on this class's logger, and
     * {@link #disabled()} while nobody is. Asked once per connection, so that turning the logger up
     * takes effect on the next connection rather than on the next restart.
     *
     * @return the shared watching detector, or the shared disabled one
     */
    public static @NotNull BlockedLoopDetector forThisJvm() {
        return isReporting() ? ENABLED : DISABLED;
    }

    /**
     * Returns a detector that reports a loop which has left a task unrun for the given time.
     *
     * <p>Each call builds a detector with a registry and a watcher thread of its own. Production
     * wants the one {@link #forThisJvm()} answers with, because a second registry would watch the
     * same loops a second time; a caller that needs a bound other than
     * {@value #DEFAULT_DEADLINE_MILLIS} milliseconds, and is willing to pay for its own thread, calls
     * this.
     *
     * @param deadlineMillis how long a loop may leave an empty task unrun before it is reported, in
     *                       milliseconds, greater than zero
     * @return a detector of its own, watching nothing until something is handed to
     *         {@link #watch(EventLoop)}
     * @throws IllegalArgumentException if the deadline is not greater than zero
     */
    public static @NotNull BlockedLoopDetector reportingAfter(final long deadlineMillis) {
        if (deadlineMillis <= 0L) {
            throw new IllegalArgumentException("A deadline is how long a loop may leave a task unrun before "
                    + "it is reported and must be greater than zero, but was " + deadlineMillis + ".");
        }
        return new BlockedLoopDetector(deadlineMillis);
    }

    /**
     * Returns the detector that watches nothing.
     *
     * <p>It starts no thread, submits no task and allocates nothing on any call. This is what
     * {@link #forThisJvm()} answers with while nobody is listening, and it exists as a value of its
     * own so that the disabled path is a thing that can be measured rather than a branch that is
     * argued about.
     *
     * @return the shared disabled detector
     */
    public static @NotNull BlockedLoopDetector disabled() {
        return DISABLED;
    }

    /**
     * Returns whether this detector watches the loops handed to it.
     *
     * @return {@code true} for a detector built by {@link #reportingAfter(long)} or answered by
     *         {@link #forThisJvm()} while the logger is up, {@code false} for {@link #disabled()}
     */
    public boolean isEnabled() {
        return this.deadlineNanos > 0L;
    }

    /**
     * Returns how long this detector lets a loop leave a task unrun before reporting it.
     *
     * @return the deadline in milliseconds, or zero for {@link #disabled()}
     */
    public long deadlineMillis() {
        return this.deadlineMillis;
    }

    /**
     * Starts watching the loop this call is being made on, and hands back what stops it again.
     *
     * <p>Called once per connection, on that connection's own event loop. A loop hosting many
     * connections is watched once however many of them ask: the second and later calls raise a count
     * on the watch that is already running, and the loop stops being watched when the last of them
     * has released its handle.
     *
     * <p>The calling thread has to be the loop's own, because that is the thread whose stack a report
     * carries and this is the one moment at which the detector can learn it without a race and
     * without a task of its own. That is required of a disabled detector too, so that a call from the
     * wrong thread is refused whether or not anybody is listening. The framework's own call site is
     * {@code ConnexChannel.install(Channel, ListenerFactory)}, which already refuses a call from
     * anywhere else.
     *
     * <p>Starting the watcher thread is retried on every call, not only the first one for a loop:
     * if the thread this class started earlier has since died - a probe that threw before this class
     * caught every kind of throwable was the way that used to happen - a call for a loop that was
     * already registered would otherwise never bring the thread back, because only a brand new loop
     * used to trigger a restart.
     *
     * @param loop the event loop to watch, which must be the loop this call is running on
     * @return a handle whose {@link Watch#release()} gives up this connection's share of the watch,
     *         and which does nothing at all when this detector is disabled
     * @throws NullPointerException  if the loop is {@code null}
     * @throws IllegalStateException if this call was not made from that loop's own thread
     */
    public @NotNull Watch watch(final @NotNull EventLoop loop) {
        Objects.requireNonNull(loop, "loop");
        // Asked before the enabled check rather than after it, so that a call from the wrong thread
        // is refused whether or not anyone has turned the detector on. It costs a thread comparison
        // and allocates nothing, which is what keeps the disabled path below free.
        if (!loop.inEventLoop()) {
            throw new IllegalStateException("A loop is watched from its own thread, so that the detector "
                    + "knows whose stack trace to read when that thread stops answering, and this call was "
                    + "made from " + Thread.currentThread().getName() + ". Wrap it in "
                    + "loop.execute(...), or make it from a ChannelInitializer, which already runs there.");
        }
        if (this.deadlineNanos == 0L) {
            return NOT_WATCHING;
        }
        final Thread loopThread = Thread.currentThread();
        final WatchedLoop watchedLoop;
        synchronized (this.watched) {
            final WatchedLoop existing = this.watched.get(loop);
            if (existing == null) {
                watchedLoop = new WatchedLoop(loop, loopThread);
                this.watched.put(loop, watchedLoop);
            } else {
                existing.connections++;
                watchedLoop = existing;
            }
            try {
                startWatching();
            } catch (final RuntimeException | Error failedToStart) {
                // Whatever share this call was about to take, whether of a brand new entry or of one
                // that already existed, is given back here: nothing will ever probe this entry if
                // the thread meant to do it never started, so a share of it must not linger either.
                if (--watchedLoop.connections == 0) {
                    this.watched.remove(loop);
                }
                throw failedToStart;
            }
        }
        return new Watch(this, loop, watchedLoop);
    }

    /**
     * Returns how many loops this detector is watching right now.
     *
     * <p>Test-only. Nothing in production asks, and the answer is a snapshot that another thread may
     * already have changed; what a test uses it for is to see that a loop which has shut down stops
     * being watched rather than being probed forever.
     *
     * @return the number of loops with at least one unreleased watch, or which have not yet been
     *         found shut down
     */
    int watchedLoopCount() {
        synchronized (this.watched) {
            return this.watched.size();
        }
    }

    /**
     * Returns how many times the canary has actually run on the given loop.
     *
     * <p>Test-only. A test that only asserts a loop went unreported cannot tell "the canary ran
     * repeatedly and the loop was healthy" from "the whole mechanism was never exercised", and this
     * is what tells them apart.
     *
     * @param loop the loop to ask about
     * @return how many times the canary has run since this loop started being watched, or {@code -1}
     *         if it is not being watched at all
     */
    int canaryRunsForTests(final @NotNull EventLoop loop) {
        synchronized (this.watched) {
            final WatchedLoop watchedLoop = this.watched.get(loop);
            return watchedLoop == null ? -1 : watchedLoop.canaryRunCount.get();
        }
    }

    /**
     * Returns whether this detector's watcher thread is currently running.
     *
     * <p>Test-only. What proves a report was never written because nothing was ever wrong, rather
     * than because the thread meant to notice had already died.
     *
     * @return {@code true} if the watcher thread exists and has not finished
     */
    boolean watcherIsAliveForTests() {
        synchronized (this.watched) {
            return this.worker != null && this.worker.isAlive();
        }
    }

    /**
     * Returns the frame that a blocked loop's stack says the blocking happened in.
     *
     * <p>The first frame belonging to neither the platform, nor the transport running the loop, nor
     * this framework carrying the packet to it - which is the application's own code, and the only
     * frame in the trace whose author can do anything about it. {@code java.}, {@code jdk.} and
     * {@code sun.} are all treated as platform: blocking socket and file IO, {@code SSLSocket}, most
     * JDBC drivers and {@code HttpURLConnection} report their wait inside {@code sun.nio.ch.*} or
     * {@code jdk.internal.*} rather than under an application's own package, and naming either
     * instead of skipping it would name the JDK's own frame for the single most common real blocking
     * call rather than the application code that reached it.
     *
     * <p>When every frame belongs to one of those, the top of the stack is answered instead: a loop
     * stuck inside the transport or the platform itself has no application frame to name, and what
     * the thread is actually doing is the next most useful thing to say. An empty trace - a thread
     * that has since terminated - has nothing to answer with.
     *
     * @param trace the loop thread's stack, most recent frame first, as
     *              {@link Thread#getStackTrace()} returns it
     * @return the frame to name, or {@code null} if the trace is empty
     */
    private static @Nullable StackTraceElement blockingFrame(final @NotNull StackTraceElement @NotNull [] trace) {
        for (final StackTraceElement frame : trace) {
            final String className = frame.getClassName();
            if (className.startsWith(FRAMEWORK_PACKAGE_PREFIX)
                    || className.startsWith(TRANSPORT_PACKAGE_PREFIX)
                    || className.startsWith(JAVA_PACKAGE_PREFIX)
                    || className.startsWith(JDK_PACKAGE_PREFIX)
                    || className.startsWith(SUN_PACKAGE_PREFIX)) {
                continue;
            }
            return frame;
        }
        return trace.length == 0 ? null : trace[0];
    }

    /**
     * Starts the watcher thread if this detector has none running. Called with {@link #watched} held.
     *
     * @throws RuntimeException or {@link Error} if the thread failed to start, in which case
     *         {@link #worker} is left exactly as it was found - {@code null} - so the next call tries
     *         again rather than believing a thread is running that never did
     */
    private void startWatching() {
        if (this.worker != null) {
            return;
        }
        final Thread thread = new Thread(this::watchUntilNothingIsWatched,
                "connex-blocked-loop-detector-" + WORKER_SEQUENCE.incrementAndGet());
        // A daemon, because a watch nobody released must not be what keeps a JVM from exiting: this
        // thread reports a problem and is never part of finishing any work.
        thread.setDaemon(true);
        // Started before the field is assigned: if starting throws, nothing has actually begun
        // running, and the field must stay null rather than name a thread that never started.
        thread.start();
        this.worker = thread;
    }

    /**
     * Probes every watched loop, once per {@link #probeIntervalMillis}, until nothing is left to
     * watch.
     *
     * <p>Exits when the last watch is released, and is started again by the next
     * {@link #watch(EventLoop)}. An interrupt is taken as the same instruction: the flag is restored
     * and the thread ends. Either way, and even if a probe threw something this method never
     * expected, {@link #worker} is cleared in a {@code finally} so that whatever ended this thread,
     * the next {@link #watch(EventLoop)} call - for a new loop or one already registered - starts a
     * replacement rather than finding a field that still names a thread that is no longer running.
     */
    private void watchUntilNothingIsWatched() {
        try {
            probeUntilNothingIsWatched();
        } finally {
            synchronized (this.watched) {
                this.worker = null;
            }
        }
    }

    /**
     * The body {@link #watchUntilNothingIsWatched()} runs under its own cleanup.
     */
    private void probeUntilNothingIsWatched() {
        final List<WatchedLoop> due = new ArrayList<>();
        while (true) {
            synchronized (this.watched) {
                if (this.watched.isEmpty()) {
                    return;
                }
                due.clear();
                due.addAll(this.watched.values());
            }
            final long now = System.nanoTime();
            for (int index = 0; index < due.size(); index++) {
                final WatchedLoop watchedLoop = due.get(index);
                try {
                    probe(watchedLoop, now);
                } catch (final Throwable escaped) {
                    // Whatever this was - a logging binding throwing, a custom RejectedExecutionHandler
                    // throwing something of its own, anything else this class did not anticipate - one
                    // loop's probe failing must not be the reason every other loop this thread watches
                    // goes unprobed for the rest of the process, which is what unwinding this method
                    // uncaught used to cost.
                    if (isReporting()) {
                        LOGGER.trace("A probe of the event loop {} failed and will be retried at the next "
                                + "deadline.", watchedLoop.thread.getName(), escaped);
                    }
                }
            }
            try {
                Thread.sleep(this.probeIntervalMillis);
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Decides one loop's fate for this pass: submits a canary if none is outstanding, retries a
     * submission the loop's own queue had no room for, or decides that the canary already outstanding
     * has been unrun for long enough to name a frame worth remembering or worth reporting.
     *
     * @param watchedLoop the loop to probe
     * @param now         the reading of {@link System#nanoTime()} this whole pass is measured against
     */
    private void probe(final @NotNull WatchedLoop watchedLoop, final long now) {
        final EventLoop loop = watchedLoop.loop;
        // Asked directly rather than inferred from a rejected submission, so that a loop whose own
        // queue is merely full - alive, just backed up - is never mistaken for one that is gone.
        if (loop.isShutdown() || loop.isTerminated()) {
            stopWatching(loop);
            return;
        }
        if (!isReporting()) {
            // Nobody is listening: resubmitting a canary here would still wake an otherwise-parked
            // loop for a diagnostic nobody asked to see, so this episode's state is dropped and this
            // loop starts fresh the next time an operator turns the logger back up, rather than
            // reporting on a sample taken from before the pause.
            watchedLoop.outstanding = false;
            watchedLoop.canaryInFlight = false;
            watchedLoop.reported = false;
            watchedLoop.suspectedFrame = null;
            return;
        }
        if (watchedLoop.outstanding && watchedLoop.canaryInFlight && watchedLoop.canaryRan.get()) {
            watchedLoop.outstanding = false;
            watchedLoop.reported = false;
            watchedLoop.suspectedFrame = null;
        }
        if (!watchedLoop.outstanding) {
            watchedLoop.canaryRan.set(false);
            watchedLoop.canaryInFlight = submitTheCanary(watchedLoop);
            watchedLoop.outstanding = true;
            watchedLoop.submittedAtNanos = now;
            return;
        }
        if (!watchedLoop.canaryInFlight) {
            // The loop's own queue had no room for the canary last time this was tried. The deadline
            // below is still measured from the first time that happened, so a queue that stays full
            // for as long as a genuinely stuck handler would is reported the same way that handler
            // would be - this class already cannot tell the two apart, and pretending otherwise here
            // would only make the queue's case the one that is never noticed.
            watchedLoop.canaryInFlight = submitTheCanary(watchedLoop);
        }
        final long unrunFor = now - watchedLoop.submittedAtNanos;
        if (watchedLoop.reported || unrunFor < this.deadlineNanos) {
            return;
        }
        final StackTraceElement[] trace = watchedLoop.thread.getStackTrace();
        final StackTraceElement frame = blockingFrame(trace);
        if (frame != null && frame.equals(watchedLoop.suspectedFrame)) {
            report(watchedLoop, trace, frame, unrunFor);
            watchedLoop.reported = true;
            watchedLoop.suspectedFrame = null;
        } else {
            watchedLoop.suspectedFrame = frame;
        }
    }

    /**
     * Hands the canary to the loop, and answers whether it was accepted.
     *
     * @param watchedLoop the loop to submit to
     * @return {@code true} if the canary was accepted, {@code false} if the loop's own queue had no
     *         room for it right now or a custom {@code RejectedExecutionHandler} raised something
     *         else entirely - either way, not proof the loop is gone, only that this attempt failed
     */
    private static boolean submitTheCanary(final @NotNull WatchedLoop watchedLoop) {
        try {
            watchedLoop.loop.execute(watchedLoop.canary);
            return true;
        } catch (final RuntimeException | Error notAcceptedRightNow) {
            return false;
        }
    }

    /**
     * Forgets a loop that has actually terminated, whatever its watches say.
     *
     * <p>A loop that has terminated never runs another task, so a watch on it would be probed for as
     * long as the process lives and report the loop as blocked one deadline later. Handles that were
     * never released find nothing to release and say nothing about it - {@link Watch#release()}
     * checks the entry it names is still the one it was handed before it decrements anything, which
     * is what keeps a handle that arrives after this from reaching into whatever loop happens to sit
     * at the same key next.
     *
     * @param loop the loop to stop watching
     */
    private void stopWatching(final @NotNull EventLoop loop) {
        synchronized (this.watched) {
            this.watched.remove(loop);
        }
    }

    /**
     * Gives up one connection's share of a watch, and stops watching the loop when it was the last.
     *
     * @param watch the handle being released, which is ignored if it has already been released, or if
     *              the entry it names is no longer the one it was handed - forgotten by
     *              {@link #stopWatching(EventLoop)}, or replaced by a later watch on the same loop
     */
    private void release(final @NotNull Watch watch) {
        synchronized (this.watched) {
            if (watch.released) {
                return;
            }
            watch.released = true;
            final WatchedLoop current = this.watched.get(watch.loop);
            if (current == null || current != watch.watchedLoop) {
                return;
            }
            if (--current.connections == 0) {
                this.watched.remove(watch.loop);
            }
        }
    }

    /**
     * Writes the one line that says which loop stopped answering and what it is sitting in.
     *
     * @param watchedLoop   the loop that has not run its canary
     * @param trace         the loop thread's stack at the moment the confirming sample was taken
     * @param blockingFrame the frame {@link #blockingFrame(StackTraceElement[])} named in that trace,
     *                      already confirmed equal to the sample before it
     * @param unrunForNanos how long the canary has been outstanding
     */
    private static void report(final @NotNull WatchedLoop watchedLoop,
                               final @NotNull StackTraceElement @NotNull [] trace,
                               final @NotNull StackTraceElement blockingFrame,
                               final long unrunForNanos) {
        if (!isReporting() || !acquireProcessWideBudget()) {
            return;
        }
        final StringBuilder line = new StringBuilder(TYPICAL_REPORT);
        line.append("The event loop ").append(watchedLoop.thread.getName())
                .append(" has not run a task handed to it ")
                .append(TimeUnit.NANOSECONDS.toMillis(unrunForNanos))
                .append(" ms ago, so every connection on that loop is waiting. ");
        line.append("It is blocked in ").append(blockingFrame).append('.');
        for (int frame = 0; frame < trace.length && frame < FRAMES_REPORTED; frame++) {
            line.append("\n\tat ").append(trace[frame]);
        }
        if (trace.length > FRAMES_REPORTED) {
            line.append("\n\t... and ").append(trace.length - FRAMES_REPORTED).append(" more frames");
        }
        LOGGER.trace(line.toString());
    }

    /**
     * Spends one token of the process-wide budget, or answers that none is left this second.
     *
     * <p>The same fixed-window shape {@link RejectionReporter#acquireProcessWideBudget()} uses for a
     * different, peer-driven path: it refills {@value #LINES_PER_SECOND} tokens at the start of every
     * {@link #WINDOW_NANOS}-wide window and answers {@code false} for the rest of it once that
     * window's tokens are spent, however many loops are reporting at once.
     *
     * @return {@code true} if a token was taken and the caller may go on to build and log a line,
     *         {@code false} if this second's process-wide budget is already spent
     */
    static boolean acquireProcessWideBudget() {
        final long now = clock.getAsLong();
        while (true) {
            final Window current = PROCESS_WIDE_WINDOW.get();
            final Window window = now - current.startNanos() >= WINDOW_NANOS
                    ? new Window(now, 0)
                    : current;
            if (window.used() >= LINES_PER_SECOND) {
                PROCESS_WIDE_WINDOW.compareAndSet(current, window);
                return false;
            }
            final Window next = new Window(window.startNanos(), window.used() + 1);
            if (PROCESS_WIDE_WINDOW.compareAndSet(current, next)) {
                return true;
            }
        }
    }

    /**
     * Clears the process-wide budget and, if it was replaced, the test clock behind it.
     *
     * <p>Test-only. The budget is a single window shared by the whole JVM, so without this a flood
     * driven by one test would spend tokens a later test in the same fork then finds already gone.
     */
    static void resetProcessWideBudgetForTests() {
        PROCESS_WIDE_WINDOW.set(new Window(clock.getAsLong(), 0));
    }

    /**
     * One process-wide window: when it opened, and how many of this second's tokens are already
     * spent.
     *
     * @param startNanos the {@link #clock} reading this window opened at
     * @param used       how many of this window's {@value #LINES_PER_SECOND} tokens are already spent
     */
    private record Window(long startNanos, int used) {
    }

    /**
     * One connection's share of the watch on one loop, and the only thing that ends it.
     *
     * <p>Handed out by {@link BlockedLoopDetector#watch(EventLoop)}, one per connection, however many
     * connections share the loop underneath: the loop is watched once and this is a share of that one
     * watch rather than a watch of its own. The loop stops being watched when the last share has been
     * given back, so a share nobody releases is a canary submitted to that loop for as long as the
     * process lives - which is why the framework's own caller releases from both places a connection
     * can end, rather than from whichever of them it expects.
     *
     * <p>A handle answered by {@link BlockedLoopDetector#disabled()} took nothing and gives nothing
     * back; releasing it is legal and does nothing at all.
     *
     * <h2>Thread safety</h2>
     *
     * <p>{@link #release()} may be called from any thread and any number of times, and only the first
     * call does anything. Both of those matter to the caller rather than being incidental: a
     * connection's share is given back by whichever of the uninstall and the channel's own close
     * comes first, those are two different call sites that cannot see each other's outcome, and the
     * close future notifies on the event loop while an uninstall may not. The state that decides
     * which call was first is read and written under the detector's own registry monitor, which is
     * what makes releasing from two places safe rather than lucky.
     *
     * {@snippet lang=java :
     * // On the loop's own thread, because that is the thread a report reads a stack trace off.
     * BlockedLoopDetector.Watch watch = BlockedLoopDetector.forThisJvm().watch(channel.eventLoop());
     *
     * // From wherever this connection turns out to end, and from both of them if both happen.
     * channel.closeFuture().addListener(closed -> watch.release());
     * watch.release();
     * }
     *
     * @author Erik Pförtner
     * @see BlockedLoopDetector#watch(EventLoop)
     * @since 0.1.0
     */
    public static final class Watch {

        /**
         * The detector this share belongs to, and {@code null} for the shared handle a disabled
         * detector answers with, which has nothing to give back.
         */
        private final @Nullable BlockedLoopDetector detector;

        /**
         * The loop this share is on, {@code null} for exactly the same handle {@link #detector} is.
         */
        private final @Nullable EventLoop loop;

        /**
         * The specific watch episode this share was taken from, {@code null} for the same handle
         * {@link #detector} is. Releasing checks this against whatever entry currently sits at
         * {@link #loop} before decrementing anything, which is what keeps a share taken from an
         * episode that has since ended - forgotten because the loop terminated, or replaced by a
         * later connection's fresh watch on the same loop - from reaching into whichever episode
         * happens to occupy that key when it is finally released.
         */
        private final @Nullable Object watchedLoop;

        /**
         * Whether this share has already been given back. Read and written under the detector's own
         * registry monitor, which is what makes releasing from two places safe rather than lucky.
         */
        private boolean released;

        /**
         * Remembers what a release has to give back.
         *
         * @param detector    the detector holding the watch, or {@code null} for the shared handle
         *                    that releases nothing
         * @param loop        the loop being watched, or {@code null} for that same handle
         * @param watchedLoop the episode this share belongs to, or {@code null} for that same handle
         */
        private Watch(final @Nullable BlockedLoopDetector detector,
                      final @Nullable EventLoop loop,
                      final @Nullable Object watchedLoop) {
            this.detector = detector;
            this.loop = loop;
            this.watchedLoop = watchedLoop;
        }

        /**
         * Gives this connection's share of the watch back, and does nothing on any call after the
         * first.
         *
         * <p>The loop stops being watched once every share of it has been released. A handle from a
         * disabled detector releases nothing, because it took nothing.
         */
        public void release() {
            final BlockedLoopDetector owner = this.detector;
            if (owner == null) {
                return;
            }
            owner.release(this);
        }
    }

    /**
     * One watched loop: the thread to read a trace off, how many connections are asking for it, and
     * where the canary has got to.
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    private static final class WatchedLoop {

        /**
         * The loop the canary is submitted to.
         */
        private final EventLoop loop;

        /**
         * The loop's own thread, learned from the install that started the watch, and the thread a
         * report reads its stack off.
         */
        private final Thread thread;

        /**
         * The one task submitted over and over, built once here rather than per probe: it captures
         * this loop and nothing else, so the same instance serves every deadline.
         */
        private final Runnable canary;

        /**
         * Whether the canary submitted last has run. Written on the watched loop and read by the
         * watcher, which is the one field here that crosses a thread.
         */
        private final AtomicBoolean canaryRan = new AtomicBoolean();

        /**
         * How many times the canary has run since this loop started being watched. Test-only, and
         * the same thread-crossing reason {@link #canaryRan} is an atomic applies here too.
         */
        private final AtomicInteger canaryRunCount = new AtomicInteger();

        /**
         * How many connections are asking for this loop to be watched. Guarded by the detector's
         * registry monitor.
         */
        private int connections = 1;

        /**
         * Whether this loop currently lacks confirmed proof of life - either a canary is queued and
         * has not yet run, or the last attempt to queue one was rejected. Watcher thread only.
         */
        private boolean outstanding;

        /**
         * Whether the canary is actually sitting in the loop's queue right now, as opposed to having
         * been rejected by a queue with no room left. Watcher thread only, and meaningless while
         * {@link #outstanding} is false.
         */
        private boolean canaryInFlight;

        /**
         * When this loop was first found without confirmed proof of life, as a
         * {@link System#nanoTime()} reading. Watcher thread only, and meaningless while
         * {@link #outstanding} is false. Not reset by a rejected retry, so a queue that stays full is
         * measured against the same instant a genuinely stuck handler would be.
         */
        private long submittedAtNanos;

        /**
         * Whether the outstanding episode has already been reported, so that a loop stuck for an hour
         * is one line rather than one a deadline. Watcher thread only.
         */
        private boolean reported;

        /**
         * The frame the previous overdue sample named, kept so the next sample can be compared
         * against it - two consecutive samples naming the same frame is what this class reports, one
         * sample on its own never is. Watcher thread only.
         */
        private @Nullable StackTraceElement suspectedFrame;

        /**
         * Remembers the loop and the thread running it.
         *
         * @param loop   the loop to watch
         * @param thread that loop's own thread, which is the thread that called
         *               {@link BlockedLoopDetector#watch(EventLoop)}
         */
        private WatchedLoop(final @NotNull EventLoop loop, final @NotNull Thread thread) {
            this.loop = loop;
            this.thread = thread;
            this.canary = () -> {
                this.canaryRan.set(true);
                this.canaryRunCount.incrementAndGet();
            };
        }
    }
}
