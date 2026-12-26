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
 * <h2>Thread safety</h2>
 *
 * <p>Stateless. Called on the event loop of the connection the violation belongs to.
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
        if (!isReporting()) {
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
