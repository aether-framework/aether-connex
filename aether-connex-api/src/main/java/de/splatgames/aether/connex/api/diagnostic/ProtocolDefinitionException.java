package de.splatgames.aether.connex.api.diagnostic;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.util.List;

/**
 * The developer built the protocol wrong.
 *
 * <p>This is one of the framework's two error families, and it is the one that is nobody's normal
 * operating condition: a duplicate packet id, a packet with no codec, a phase referenced but never
 * declared. It surfaces when the protocol is built, at startup, rather than when the first bad byte
 * arrives, and it carries every mistake found in that build rather than the first one.
 *
 * <p>The other family is {@link ProtocolViolationException}, which means the peer misbehaved. The
 * two share no supertype below {@link RuntimeException}, so a caller tells them apart by catching
 * one or the other and never by reading a message.
 *
 * <h2>Reading it</h2>
 *
 * <p>{@link #problems()} returns the diagnostics, each with its {@link DiagnosticCode}, the source
 * location it was made at and the line saying what to do instead. {@link #getMessage()} renders the
 * same information for a console, numbered, one problem per block. A tool reads the list; a person
 * reads the message. Neither has to parse the other.
 *
 * <h2>Constructing it</h2>
 *
 * <p>There is no public constructor. The exception is what
 * {@link CollectedProblems#throwIfAny()} raises, which is what makes an exception announcing zero
 * problems impossible to build rather than merely discouraged.
 *
 * {@snippet lang=java :
 * try {
 *     buildTheProtocol();
 * } catch (ProtocolDefinitionException failure) {
 *     // Every mistake in the definition, not just the first one.
 *     for (Diagnostic problem : failure.problems()) {
 *         log.error("{} at {}: {} Fix: {}",
 *                 problem.code().id(), problem.location(), problem.description(), problem.action());
 *     }
 *     throw failure;
 * }
 * }
 *
 * @author Erik Pförtner
 * @see CollectedProblems
 * @see Diagnostic
 * @since 0.1.0
 */
public final class ProtocolDefinitionException extends RuntimeException {

    /**
     * Fixed rather than computed, so a stream written by an earlier release still reads: this round
     * added {@link #readObject(ObjectInputStream)}, which changes the computed default value without
     * changing anything about what this exception carries.
     */
    private static final long serialVersionUID = 1L;

    /**
     * Supplied by {@link CollectedProblems#throwIfAny()} which copies before throwing, so the list
     * cannot change under a caller that is still reading it. Not {@code final}, because
     * {@link #readObject(ObjectInputStream)} re-wraps whatever the stream supplied with
     * {@link List#copyOf(java.util.Collection)} before this field is ever read, and a final field
     * cannot be reassigned there.
     */
    private List<Diagnostic> problems;

    /**
     * Creates an exception carrying the given problems.
     *
     * <p>Package-private because {@link CollectedProblems#throwIfAny()} is the only caller, and
     * because it is the only caller there is no empty case to define.
     *
     * @param problems the collected problems, immutable and never empty
     */
    ProtocolDefinitionException(final @NotNull List<Diagnostic> problems) {
        super(render(problems));
        this.problems = problems;
    }

    /**
     * Returns every mistake found while the protocol was built, in the order they were found.
     *
     * @return the collected problems, immutable and never empty
     */
    public @NotNull List<Diagnostic> problems() {
        return this.problems;
    }

    /**
     * Rejects a stream that would otherwise hand back an exception announcing zero problems, or no
     * problems at all, and re-wraps whatever the stream supplied so the result is immutable again.
     *
     * <p>{@link #problems} takes whatever a stream supplies with no constructor run on the read path
     * to stop it: a stream built or edited by hand could hand back a {@code null} list, an empty one,
     * or a mutable one a caller could then change out from under every other reader. The settlement
     * that an exception reporting zero problems is unrepresentable is a decision made at construction
     * time everywhere else in this class; this method is what keeps it true on the deserialization
     * path as well.
     *
     * @param in the stream to read this exception's fields from
     * @throws IOException            if the underlying stream fails to read
     * @throws ClassNotFoundException if a class named in the stream cannot be found
     * @throws InvalidObjectException if the problems are {@code null} or empty
     */
    private void readObject(final ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        if (this.problems == null || this.problems.isEmpty()) {
            throw new InvalidObjectException(
                    "A ProtocolDefinitionException must carry at least one problem.");
        }
        this.problems = List.copyOf(this.problems);
    }

    /**
     * Renders the problems the way a developer reads them, numbered and one block each.
     *
     * <p>The location is written the way a stack frame is written, because that is the form an IDE
     * and a terminal both turn into a link to the line. Lines are separated with {@code \n} rather
     * than the platform separator so that the same definition produces the same message on every
     * machine and in every log.
     *
     * @param problems the collected problems, never empty
     * @return the rendered report
     */
    private static @NotNull String render(final @NotNull List<Diagnostic> problems) {
        final StringBuilder report = new StringBuilder();
        report.append("The protocol definition has ").append(problems.size());
        report.append(problems.size() == 1 ? " problem." : " problems.");

        int index = 1;
        for (final Diagnostic problem : problems) {
            report.append("\n\n  ").append(index).append(") ")
                    .append(problem.code()).append(" at ").append(problem.location())
                    .append("\n     ").append(problem.description())
                    .append("\n     Fix: ").append(problem.action());
            index++;
        }
        return report.toString();
    }
}
