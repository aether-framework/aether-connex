package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.SocketAddress;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;

/**
 * Writes the one line a connection ended by a {@link ProtocolViolationException} leaves in the log,
 * when no handler of the application's own took the violation.
 *
 * <p>A violation is announced into the pipeline, and a handler behind the framework's own may answer
 * it. Where none does, Netty's tail of the pipeline would log it as a warning that the last handler
 * did not handle an exception, with the whole stack trace, which reads like a bug in the
 * application. A violation is not one: the peer sent something the protocol does not allow, and the
 * connection was closed for it, as intended. So the dispatcher, when it is the last handler, hands
 * the violation here instead, and this writes one line: the diagnostic code, the remote address, the
 * phase, and the violation's own message.
 *
 * <h2>Levels</h2>
 *
 * <p>The line goes to a logger named after this class, at {@code INFO}: a peer that is refused is
 * part of an ordinary day on a public port rather than a warning, and it is still what an operator
 * asking why a connection ended wants to see. It is one line per violation, and a connection ends on
 * its first, so it is one line per refused connection. The stack trace is attached only at
 * {@code DEBUG}: it shows where in the framework the violation was found, which a developer of a
 * codec may want and an operator does not. Setting this one logger to {@code WARN} silences the line.
 *
 * <h2>What bounds it</h2>
 *
 * <p>At most {@value #LINES_PER_SECOND} lines per second are written, like the other refusal lines
 * ({@link RejectionReporter}). The budget is one fixed window for the whole JVM, refilled at the
 * start of every second and shared by every connection; a line arriving once this second's budget
 * is spent is dropped. The budget is separate from {@link RejectionReporter}'s, so neither kind of
 * line uses up the other's.
 *
 * <h2>Thread safety</h2>
 *
 * <p>The one piece of state is the process-wide budget, updated lock-free from every connection's
 * event loop. Called on the event loop of the connection the violation belongs to.
 *
 * {@snippet lang=java :
 * // In the dispatcher, for a violation no later handler will see:
 * ViolationReporter.report(ctx.channel().remoteAddress(), currentPhase, violation);
 * // AC4010 from /127.0.0.1:57200 in phase login: AC4010 Packet id 1 is not registered in this
 * // phase and direction, and this phase closes on a packet it does not expect. (phase login, ...)
 * }
 *
 * @author Erik Pförtner
 * @see PacketDispatcher
 * @since 0.1.1
 */
public final class ViolationReporter {

    /**
     * The logger the line is written to, so that an operator can turn it up or down on its own.
     */
    private static final Logger LOGGER = LoggerFactory.getLogger(ViolationReporter.class);

    /**
     * Any Unicode line-break sequence. The line is one line, so a message or an address that carries
     * one has it replaced with a space.
     */
    private static final Pattern LINE_BREAK = Pattern.compile("\\R");

    /**
     * How many lines the process-wide budget refills every second: the same number as
     * {@link RejectionReporter#LINES_PER_SECOND}.
     */
    static final int LINES_PER_SECOND = RejectionReporter.LINES_PER_SECOND;

    /**
     * The width of the window the budget refills, against {@link #clock}.
     */
    private static final long WINDOW_NANOS = TimeUnit.SECONDS.toNanos(1);

    /**
     * The clock the budget reads. Package-private so a test can step it by hand instead of waiting a
     * real second; production code never assigns it.
     */
    static LongSupplier clock = System::nanoTime;

    /**
     * The process-wide window the budget spends from.
     */
    private static final AtomicReference<Window> PROCESS_WIDE_WINDOW =
            new AtomicReference<>(new Window(clock.getAsLong(), 0));

    private ViolationReporter() {
    }

    /**
     * Returns whether a line would be written now.
     *
     * @return {@code true} if this class's logger is enabled at {@code INFO}
     */
    public static boolean isReporting() {
        return LOGGER.isInfoEnabled();
    }

    /**
     * Writes the one line for a violation that ended a connection.
     *
     * <p>The phase is the one the violation names, where it names a packet, and otherwise the phase
     * the connection was in when the violation reached the dispatcher - a violation of the framing,
     * raised before any packet id was read, names none.
     *
     * @param remote       the address of the peer, or {@code null} if the channel has none any more
     * @param currentPhase the phase the connection is in
     * @param violation    the violation that ended the connection
     * @throws NullPointerException if the phase or the violation is {@code null}
     */
    public static void report(final @Nullable SocketAddress remote,
                              final @NotNull PhaseId currentPhase,
                              final @NotNull ProtocolViolationException violation) {
        Objects.requireNonNull(currentPhase, "currentPhase");
        Objects.requireNonNull(violation, "violation");
        if (!isReporting() || !acquireProcessWideBudget()) {
            return;
        }
        final String line = lineFor(remote, currentPhase, violation);
        if (LOGGER.isDebugEnabled()) {
            LOGGER.info(line, violation);
        } else {
            LOGGER.info(line);
        }
    }

    /**
     * Spends one line of the process-wide budget, or answers that none is left this second.
     *
     * @return {@code true} if a line may be written, {@code false} if this second's
     *         {@value #LINES_PER_SECOND} lines are already spent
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
     * Clears the process-wide budget. Test-only, so that lines one test spent are not missing in
     * the next one in the same fork.
     */
    static void resetProcessWideBudgetForTests() {
        PROCESS_WIDE_WINDOW.set(new Window(clock.getAsLong(), 0));
    }

    /**
     * One window of the budget: when it opened, and how many of its lines are spent.
     *
     * @param startNanos the {@link #clock} reading the window opened at
     * @param used       how many lines of this window are spent
     */
    private record Window(long startNanos, int used) {
    }

    /**
     * Builds the line {@link #report} writes.
     *
     * @param remote       the address of the peer, or {@code null}
     * @param currentPhase the phase the connection is in
     * @param violation    the violation that ended the connection
     * @return one line, with no line break in it
     */
    static @NotNull String lineFor(final @Nullable SocketAddress remote,
                                   final @NotNull PhaseId currentPhase,
                                   final @NotNull ProtocolViolationException violation) {
        final PhaseId phase = violation.context().map(PacketContext::phase).orElse(currentPhase);
        final String message = Objects.requireNonNullElse(violation.getMessage(), violation.code().toString());
        return oneLine(violation.code() + " from " + remote + " in phase " + phase.name()
                + ": " + message);
    }

    /**
     * Replaces every line break in the text with a space.
     *
     * @param text the text
     * @return the text on one line
     */
    private static @NotNull String oneLine(final @NotNull String text) {
        return LINE_BREAK.matcher(text).replaceAll(" ");
    }
}
