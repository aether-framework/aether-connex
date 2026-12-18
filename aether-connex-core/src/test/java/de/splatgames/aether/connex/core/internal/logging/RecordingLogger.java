package de.splatgames.aether.connex.core.internal.logging;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Marker;
import org.slf4j.event.Level;
import org.slf4j.helpers.LegacyAbstractLogger;
import org.slf4j.helpers.MessageFormatter;

import java.io.PrintStream;
import java.util.Objects;

// WARN and ERROR that no open capture covers go to a sink, and everything below them is dropped.
// Netty picks slf4j over java.util.logging the moment a provider is on the classpath, and its
// PARANOID leak reports are logged at ERROR - so a provider that swallowed them would make a leak
// invisible in exactly the Surefire output the build is read for.
final class RecordingLogger extends LegacyAbstractLogger {

    // Package-private and swappable so a test can read what this class would have printed without
    // reassigning System.err itself. System.setErr is process-wide, and this module leaves event
    // loops running in the same fork after finishAndReleaseAll: a Netty leak report the PARANOID
    // detector emits from one of those loops during the window a test held System.err redirected
    // would be diverted into that test's own buffer instead of reaching the real stream, silently
    // discarded or misattributed depending on the assertion. Swapping this field instead touches
    // nothing any other thread reads.
    static PrintStream sink = System.err;

    RecordingLogger(final @NotNull String name) {
        this.name = name;
    }

    @Override
    public boolean isTraceEnabled() {
        return RecordedLogs.isEnabled(this.name, Level.TRACE);
    }

    @Override
    public boolean isDebugEnabled() {
        return RecordedLogs.isEnabled(this.name, Level.DEBUG);
    }

    @Override
    public boolean isInfoEnabled() {
        return RecordedLogs.isEnabled(this.name, Level.INFO);
    }

    @Override
    public boolean isWarnEnabled() {
        return true;
    }

    @Override
    public boolean isErrorEnabled() {
        return true;
    }

    @Override
    protected @Nullable String getFullyQualifiedCallerName() {
        return null;
    }

    @Override
    protected void handleNormalizedLoggingCall(final @NotNull Level level,
                                               final @Nullable Marker marker,
                                               final @Nullable String messagePattern,
                                               final Object @Nullable [] arguments,
                                               final @Nullable Throwable throwable) {
        final String message = Objects.requireNonNullElse(
                MessageFormatter.basicArrayFormat(messagePattern, arguments), "");
        if (RecordedLogs.record(this.name, level, message, throwable)) {
            return;
        }
        if (level.toInt() >= Level.WARN.toInt()) {
            sink.println(level + " " + this.name + " - " + message);
            if (throwable != null) {
                throwable.printStackTrace(sink);
            }
        }
    }
}
