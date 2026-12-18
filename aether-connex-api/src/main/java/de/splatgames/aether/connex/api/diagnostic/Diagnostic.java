package de.splatgames.aether.connex.api.diagnostic;

import org.jetbrains.annotations.NotNull;

import java.io.Serializable;
import java.util.Objects;

/**
 * One mistake in a protocol definition: what is wrong, where it was written, and what to do instead.
 *
 * <p>A diagnostic is produced by {@link CollectedProblems#report(DiagnosticCode, String, String)}
 * and read back off a {@link ProtocolDefinitionException}. It carries four things, and the last two
 * are separate on purpose:
 *
 * <ul>
 *   <li>the {@link DiagnosticCode} that names the kind of mistake, so it can be searched for - the
 *       same catalog in {@link Diagnostics} also names the codes a {@link ProtocolViolationException}
 *       carries, so a code is a searchable token whether the mistake was the developer's or the
 *       peer's;</li>
 *   <li>the {@linkplain #location() source location} the mistake was made at, captured from the
 *       stack rather than passed in, so it names the line a developer has to go and edit;</li>
 *   <li>the {@linkplain #description() description}, which says what is wrong;</li>
 *   <li>the {@linkplain #action() action line}, which says what to do about it.</li>
 * </ul>
 *
 * <p>An error message that only says what is wrong leaves the reader to guess the fix, and a
 * message that only says what to do leaves them unable to tell whether it applies. Both are
 * required, both are non-blank, and both are readable separately so that a tool can present them
 * differently from a console can.
 *
 * <h2>Constructing one</h2>
 *
 * <p>The framework never builds a diagnostic through this constructor; it reports the code, the
 * description and the action to a {@link CollectedProblems}, which captures the location itself.
 * The constructor exists because a record has one, and a diagnostic built through it is a value
 * like any other, but it cannot reach a {@link ProtocolDefinitionException}: the collector accepts
 * the three parts and never a finished diagnostic.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and therefore safe to share between threads.
 *
 * {@snippet lang=java :
 * try {
 *     buildTheProtocol();
 * } catch (ProtocolDefinitionException failure) {
 *     for (Diagnostic problem : failure.problems()) {
 *         String id = problem.code().id();          // "AC1001"
 *         String where = problem.location().toString(); // "com.example.Chat.define(Chat.java:24)"
 *         String what = problem.description();      // what is wrong
 *         String fix = problem.action();            // what to do instead
 *         log.warn("{} at {}: {} Fix: {}", id, where, what, fix);
 *     }
 * }
 * }
 *
 * @param code        the code naming the kind of mistake
 * @param description what is wrong, as a sentence
 * @param action      what to do instead, as a sentence
 * @param location    the source location the mistake was made at
 * @author Erik Pförtner
 * @see CollectedProblems
 * @see ProtocolDefinitionException
 * @since 0.1.0
 */
public record Diagnostic(@NotNull DiagnosticCode code,
                         @NotNull String description,
                         @NotNull String action,
                         @NotNull StackTraceElement location) implements Serializable {

    /**
     * Creates a diagnostic from its four parts.
     *
     * @param code        the code naming the kind of mistake
     * @param description what is wrong, as a sentence
     * @param action      what to do instead, as a sentence
     * @param location    the source location the mistake was made at
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if the description or the action is blank
     */
    public Diagnostic {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(location, "location");
        if (description.isBlank()) {
            throw new IllegalArgumentException("A diagnostic description says what is wrong and must not be blank.");
        }
        if (action.isBlank()) {
            throw new IllegalArgumentException("A diagnostic action says what to do instead and must not be blank.");
        }
    }

    /**
     * Returns the diagnostic on one line, for a log that has no room for the three-line form a
     * {@link ProtocolDefinitionException} renders.
     *
     * <p>The location is written the way a stack frame is written, because that is the form an IDE
     * and a terminal both turn into a link to the line.
     *
     * @return the code, the location, the description and the action on a single line
     */
    @Override
    public @NotNull String toString() {
        return this.code + " at " + this.location + ": " + this.description + " Fix: " + this.action;
    }
}
