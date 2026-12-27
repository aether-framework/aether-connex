package de.splatgames.aether.connex.core.internal.logging;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.event.Level;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

// The one way a test in this module sees a log line, and the reason this module's test classpath
// carries an SLF4JServiceProvider of its own: slf4j-simple is the only binding that resolves here,
// it writes to System.err, and a test that read a line back off a stream it had first redirected
// would be fighting the very claim it is checking.
//
// A capture is process-wide because slf4j binds a provider once per JVM and Surefire runs a module's
// test classes in one. Open exactly one at a time, in a try-with-resources, and everything outside
// it stays disabled: RecordingLogger asks this class whether a level is on, so a class that never
// opens a capture sees a logger that answers false to every isXxxEnabled below WARN and writes
// nothing anywhere.
//
// covers() never claims a logger name outside this project's own package, whatever prefix a capture
// was opened with: RecordedLogs.capturing("", Level.TRACE) would otherwise cover every logger in the
// JVM - "io.netty.util.internal.ResourceLeakDetector".startsWith("") is true - and swallow the
// PARANOID leak detector's own reports along with everything this test meant to read.
public final class RecordedLogs implements AutoCloseable {

    // The floor covers() enforces underneath whatever prefix a capture was opened with. No test in
    // this reactor is meant to observe a line from outside this project, and a capture that could is
    // a capture that could also hide one.
    private static final String PROJECT_PREFIX = "de.splatgames.aether.connex.";

    // A capture bounds what it keeps as well as what it reports. The cost measurement drives a
    // hundred thousand lines through here on purpose, and a capture that kept them all would be
    // measuring the growth of its own list.
    static final int KEPT_LINES = 256;

    private static final AtomicReference<RecordedLogs> ACTIVE = new AtomicReference<>();

    private final String loggerNamePrefix;

    private final Level threshold;

    private final Queue<Line> kept = new ConcurrentLinkedQueue<>();

    private final AtomicInteger written = new AtomicInteger();

    // Named so that a capture nobody closed wedges every later one behind a message that says who
    // left it open, not only what it was covering.
    private final StackTraceElement openedAt;

    private RecordedLogs(final @NotNull String loggerNamePrefix, final @NotNull Level threshold,
                         final @NotNull StackTraceElement openedAt) {
        this.loggerNamePrefix = loggerNamePrefix;
        this.threshold = threshold;
        this.openedAt = openedAt;
    }

    public static @NotNull RecordedLogs capturing(final @NotNull Class<?> logger,
                                                  final @NotNull Level threshold) {
        Objects.requireNonNull(logger, "logger");
        return capturing(logger.getName(), threshold, callerOfCapturing());
    }

    public static @NotNull RecordedLogs capturing(final @NotNull String loggerNamePrefix,
                                                  final @NotNull Level threshold) {
        return capturing(loggerNamePrefix, threshold, callerOfCapturing());
    }

    private static @NotNull RecordedLogs capturing(final @NotNull String loggerNamePrefix,
                                                    final @NotNull Level threshold,
                                                    final @NotNull StackTraceElement openedAt) {
        Objects.requireNonNull(loggerNamePrefix, "loggerNamePrefix");
        Objects.requireNonNull(threshold, "threshold");
        final RecordedLogs capture = new RecordedLogs(loggerNamePrefix, threshold, openedAt);
        if (!ACTIVE.compareAndSet(null, capture)) {
            final RecordedLogs stillOpen = ACTIVE.get();
            throw new IllegalStateException(
                    "A capture is already open over \"" + stillOpen.loggerNamePrefix + "\", opened at "
                            + stillOpen.openedAt + ". One capture is process-wide, so close the one "
                            + "you have before opening another.");
        }
        return capture;
    }

    // The frame outside this class that called one of the capturing(...) overloads, so a wedged
    // capture's refusal message names whoever forgot to close it rather than only the prefix they
    // opened it over.
    private static @NotNull StackTraceElement callerOfCapturing() {
        final StackTraceElement[] stack = Thread.currentThread().getStackTrace();
        for (final StackTraceElement frame : stack) {
            if (!frame.getClassName().equals(Thread.class.getName())
                    && !frame.getClassName().equals(RecordedLogs.class.getName())) {
                return frame;
            }
        }
        throw new IllegalStateException("No caller of capturing(...) was found outside RecordedLogs.");
    }

    static boolean isEnabled(final @NotNull String loggerName, final @NotNull Level level) {
        final RecordedLogs active = ACTIVE.get();
        return active != null && active.covers(loggerName, level);
    }

    static boolean record(final @NotNull String loggerName, final @NotNull Level level,
                          final @NotNull String message, final @Nullable Throwable thrown) {
        final RecordedLogs active = ACTIVE.get();
        if (active == null || !active.covers(loggerName, level)) {
            return false;
        }
        if (active.written.incrementAndGet() <= KEPT_LINES) {
            active.kept.add(new Line(loggerName, level, message, thrown));
        }
        return true;
    }

    // What the provider printed for WARN and ERROR lines no capture covers - Netty's own among them -
    // while the action ran. Printed to the real sink afterwards as well, so a leak report another
    // thread wrote in that window is still seen in the build output.
    public static @NotNull String uncoveredWarningsWhile(final @NotNull ThrowingAction action) throws Exception {
        Objects.requireNonNull(action, "action");
        final PrintStream original = RecordingLogger.sink;
        final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        final PrintStream diverted = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        RecordingLogger.sink = diverted;
        try {
            action.run();
        } finally {
            RecordingLogger.sink = original;
            diverted.flush();
        }
        final String printed = bytes.toString(StandardCharsets.UTF_8);
        original.print(printed);
        return printed;
    }

    @FunctionalInterface
    public interface ThrowingAction {

        void run() throws Exception;
    }

    public @NotNull List<Line> lines() {
        return List.copyOf(this.kept);
    }

    public @NotNull List<String> messages() {
        final List<String> messages = new ArrayList<>();
        for (final Line line : this.kept) {
            messages.add(line.message());
        }
        return List.copyOf(messages);
    }

    public int written() {
        return this.written.get();
    }

    @Override
    public void close() {
        ACTIVE.compareAndSet(this, null);
    }

    private boolean covers(final @NotNull String loggerName, final @NotNull Level level) {
        return level.toInt() >= this.threshold.toInt()
                && loggerName.startsWith(this.loggerNamePrefix)
                && loggerName.startsWith(PROJECT_PREFIX);
    }

    public record Line(@NotNull String loggerName, @NotNull Level level, @NotNull String message,
                       @Nullable Throwable thrown) {
    }
}
