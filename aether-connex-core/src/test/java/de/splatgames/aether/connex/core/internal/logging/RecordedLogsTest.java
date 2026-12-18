package de.splatgames.aether.connex.core.internal.logging;

import io.netty.util.internal.logging.InternalLogger;
import io.netty.util.internal.logging.InternalLoggerFactory;
import io.netty.util.internal.logging.Slf4JLoggerFactory;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

class RecordedLogsTest {

    private static final String LOGGER_NAME = "de.splatgames.aether.connex.core.internal.logging.Subject";

    @Test
    void nettyRoutesItsOwnLoggingThroughThisProviderOnceItIsOnTheTestClasspath() {
        assertThat(InternalLoggerFactory.getDefaultFactory())
                .as("Netty prefers slf4j the moment a provider exists, so from here on its own "
                        + "output - the PARANOID leak detector's reports among it - arrives at the "
                        + "logger in this package rather than at java.util.logging")
                .isInstanceOf(Slf4JLoggerFactory.class);
    }

    @Test
    void anErrorNoCaptureCoversStillReachesStandardErrorSoThatALeakReportIsNotSwallowed() {
        final String written = whatReachedStandardError(
                () -> LoggerFactory.getLogger(LOGGER_NAME).error("a leak was detected"));

        assertThat(written)
                .as("a provider that dropped what no test asked for would make a leak invisible in "
                        + "exactly the Surefire output the build is read for")
                .contains("ERROR")
                .contains(LOGGER_NAME)
                .contains("a leak was detected");
    }

    @Test
    void aLineBelowWarnOutsideEveryCaptureIsDroppedWithoutTouchingAStream() {
        final String written = whatReachedStandardError(() -> {
            final Logger logger = LoggerFactory.getLogger(LOGGER_NAME);
            logger.trace("a rejection nobody asked about");
            logger.debug("a rejection nobody asked about");
            logger.info("a rejection nobody asked about");
        });

        assertThat(written)
                .as("a class that opens no capture sees a logger that writes nothing anywhere, "
                        + "which is what lets a cost measurement run in the same JVM as this one")
                .isEmpty();
    }

    @Test
    void aCaptureTakesTheLineInsteadOfTheStreamEvenAtError() {
        final String written;
        final int recorded;
        try (RecordedLogs logs = RecordedLogs.capturing(LOGGER_NAME, Level.TRACE)) {
            written = whatReachedStandardError(
                    () -> LoggerFactory.getLogger(LOGGER_NAME).error("recorded, not printed"));
            recorded = logs.written();
        }

        assertThat(recorded)
                .as("a covered line goes to the capture")
                .isOne();
        assertThat(written)
                .as("and to nothing else, so a test reading a line back is not also printing it")
                .isEmpty();
    }

    @Test
    void aCaptureKeepsABoundedNumberOfLinesAndCountsTheRest() {
        final int kept;
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(LOGGER_NAME, Level.TRACE)) {
            final Logger logger = LoggerFactory.getLogger(LOGGER_NAME);
            for (int line = 0; line < RecordedLogs.KEPT_LINES * 2; line++) {
                logger.trace("line");
            }
            kept = logs.lines().size();
            written = logs.written();
        }

        assertThat(kept)
                .as("a cost measurement drives a hundred thousand lines through here on purpose, "
                        + "and a capture that kept them all would be measuring its own list")
                .isEqualTo(RecordedLogs.KEPT_LINES);
        assertThat(written)
                .as("the count is of everything, so a bound on what is kept is not a bound on what "
                        + "the test is told happened")
                .isEqualTo(RecordedLogs.KEPT_LINES * 2);
    }

    @Test
    void aCaptureOpenedOverAnEmptyPrefixNeverCoversALoggerOutsideThisProjectsOwnPackage() {
        final String written = whatReachedStandardError(() -> {
            try (RecordedLogs logs = RecordedLogs.capturing("", Level.TRACE)) {
                LoggerFactory.getLogger("io.netty.util.internal.ResourceLeakDetector")
                        .error("LEAK: a buffer was not released before it was garbage-collected");
                assertThat(logs.written())
                        .as("\"io.netty.util.internal.ResourceLeakDetector\".startsWith(\"\") is "
                                + "true, so a capture that trusted the requested prefix alone would "
                                + "swallow the PARANOID leak detector's own report the moment a test "
                                + "opened one with an empty or over-broad prefix")
                        .isZero();
            }
        });

        assertThat(written)
                .as("a line covers() refuses is not silently dropped, it falls through to the sink "
                        + "the same as if no capture were open at all - which is what keeps a real "
                        + "leak visible")
                .contains("LEAK");
    }

    @Test
    void nettysOwnInternalLoggerReachesACaptureThroughTheBridgeEndToEnd() {
        final InternalLogger nettyLogger = InternalLoggerFactory.getInstance(LOGGER_NAME);

        final int written;
        final String message;
        try (RecordedLogs logs = RecordedLogs.capturing(LOGGER_NAME, Level.INFO)) {
            nettyLogger.info("a message obtained and logged through Netty's own bridge");
            written = logs.written();
            message = logs.messages().getFirst();
        }

        assertThat(written)
                .as("a logger obtained through InternalLoggerFactory - the way Netty's own code "
                        + "obtains one, never through org.slf4j.LoggerFactory directly - has to reach "
                        + "the same capture, or a change to RecordingLogger could break Netty's own "
                        + "logging with every other test in this class still green")
                .isOne();
        assertThat(message)
                .contains("a message obtained and logged through Netty's own bridge");
    }

    @Test
    void aCaptureCoversOnlyTheLoggerNamesItWasOpenedOver() {
        final int written;
        try (RecordedLogs logs = RecordedLogs.capturing(LOGGER_NAME, Level.TRACE)) {
            LoggerFactory.getLogger("de.splatgames.aether.connex.core.internal.logging.Other")
                    .trace("not this one");
            written = logs.written();
        }

        assertThat(written)
                .as("a capture over one logger that recorded another's lines would let a test pass "
                        + "on output from somewhere it never looked")
                .isZero();
    }

    // Swaps RecordingLogger's own sink rather than System.err: System.setErr is process-wide, and
    // this module leaves event loops running in the same fork, so a Netty leak report emitted on one
    // of those loops during the window this method holds the real stream redirected would be
    // diverted into this test's buffer instead of reaching Surefire's own output.
    private static @NotNull String whatReachedStandardError(final @NotNull Runnable work) {
        final PrintStream original = RecordingLogger.sink;
        final ByteArrayOutputStream captured = new ByteArrayOutputStream();
        try {
            RecordingLogger.sink = new PrintStream(captured, true, StandardCharsets.UTF_8);
            work.run();
        } finally {
            RecordingLogger.sink = original;
        }
        return captured.toString(StandardCharsets.UTF_8);
    }
}
