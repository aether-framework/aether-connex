package de.splatgames.aether.connex.api.diagnostic;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * A live connection was asked to take a move at a phase boundary that it is not, right now, in a
 * position to take.
 *
 * <p>This is the third carrier {@link Diagnostics}'s own documentation names: neither
 * {@link ProtocolDefinitionException}, which means the protocol was built wrong, nor
 * {@link ProtocolViolationException}, which means the peer misbehaved. The peer has done nothing
 * wrong here and the protocol may be built perfectly well - what is wrong is that this connection,
 * at this moment, cannot take the move it was asked for. Two kinds of refusal carry this type
 * today: a phase requiring an encrypted channel while nothing is protecting this connection's,
 * reported as {@code AC3004}, and a move asked for by a listener handling a packet off the event
 * loop, reported as {@code AC4012}.
 *
 * <h2>Why a subtype of {@code IllegalArgumentException} rather than a sibling family</h2>
 *
 * <p>{@link de.splatgames.aether.connex.api.connection.Connection#enterPhase(
 * de.splatgames.aether.connex.api.protocol.PhaseId)} already documents an undeclared transition as
 * an {@link IllegalArgumentException}, and the two refusals sit at the same call and close a
 * connection the same way when asked for off the event loop. A caller that only ever catches
 * {@link IllegalArgumentException} keeps working unchanged; a caller that wants to tell "the
 * definition does not allow this move at all" apart from "this connection cannot take it yet" now
 * has a type to catch rather than a substring of a message to search.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable once constructed, like any exception here.
 *
 * {@snippet lang=java :
 * try {
 *     connection.enterPhase(PhaseId.of("play"));
 * } catch (final PhaseBoundaryRefusedException refused) {
 *     log.warn("{}: {}", refused.code(), refused.getMessage());
 * }
 * }
 *
 * @author Erik Pförtner
 * @see DiagnosticCode
 * @since 0.1.0
 */
public final class PhaseBoundaryRefusedException extends IllegalArgumentException {

    /**
     * Fixed rather than computed, for the same reason {@link ProtocolViolationException} fixes its
     * own: a stream written by an earlier revision keeps reading across a change that would
     * otherwise move a computed default. Nothing of this framework has shipped yet, so no such
     * stream exists to break, but the field is written the same way from the start rather than
     * added the day it would first matter.
     */
    private static final long serialVersionUID = 1L;

    /**
     * The code naming the kind of refusal, so a log line carries a token a developer can search for
     * even when the prose around it does not say enough.
     */
    private final DiagnosticCode code;

    /**
     * Creates a refusal naming the code and the sentence explaining it.
     *
     * @param code    the code naming the kind of refusal, from {@link Diagnostics}
     * @param message the refusal, as a sentence that already names {@code code}
     * @throws NullPointerException if either argument is {@code null}
     */
    public PhaseBoundaryRefusedException(final @NotNull DiagnosticCode code, final @NotNull String message) {
        super(Objects.requireNonNull(message, "message"));
        this.code = Objects.requireNonNull(code, "code");
    }

    /**
     * Returns the code naming the kind of refusal.
     *
     * @return the code this refusal was raised with
     */
    public @NotNull DiagnosticCode code() {
        return this.code;
    }
}
