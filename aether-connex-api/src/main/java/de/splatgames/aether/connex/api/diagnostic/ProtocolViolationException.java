package de.splatgames.aether.connex.api.diagnostic;

import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.util.Objects;
import java.util.Optional;

/**
 * The peer sent something the protocol does not allow.
 *
 * <p>This is one of the framework's two error families, and it is the one that is a normal
 * operating condition. A public endpoint is spoken to by broken clients, old clients and people
 * probing it, and none of that is a defect in the application. A violation is raised on the decode
 * path, is expected to be caught and turned into a connection being closed, and is unchecked so
 * that a {@code throws} clause does not have to travel through every codec a user writes.
 *
 * <p>The other family is {@link ProtocolDefinitionException}, which means the developer built the
 * protocol wrong. The two share no supertype below {@link RuntimeException}, so a caller tells them
 * apart by catching one or the other and never by reading a message.
 *
 * <h2>What it names</h2>
 *
 * <p>A violation always names the {@linkplain #code() diagnostic code} for the kind of violation.
 * The code is what a definition error and a violation have in common while remaining unrelated
 * types: both are catalogd in {@link Diagnostics}, and "why was my packet dropped" is answerable
 * from the one searchable token in a log line rather than by reading prose.
 *
 * <p>Where the packet is known, a violation also carries its {@linkplain #context() context} - the
 * phase, the direction and the packet id, as one value. The same information appears in
 * {@link #getMessage()}, so a log line is self-contained, and is readable individually, so a handler
 * can decide what to do without parsing text.
 *
 * <h2>Violations that know no packet</h2>
 *
 * <p>The context is optional because a violation raised while a frame is still being taken apart
 * genuinely has none. The first variable-length integer in a frame is the packet id, so a bounded
 * read that rejects an over-long or non-canonical one has not learned an id yet. Such a violation is
 * built through the two-argument constructor, reports {@link Optional#empty()} from
 * {@link #context()}, and its message stops after the sentence rather than naming a phase called
 * {@code unknown} and an id of {@code -1} that a reader would have to know to distrust.
 *
 * <p>One accessor tells the two cases apart, and there is no accessor that throws. An accessor that
 * is an error under some conditions forces every caller to know which kind of violation it is
 * holding before it dares to read it, which is a worse bargain than one value that is present or
 * absent.
 *
 * <h2>What is deliberately neither family</h2>
 *
 * <p>A handler this framework installed on an application's behalf - the one a crypto stage builds,
 * above all - raises failures of its own, and they are not turned into either family. They keep the
 * type that handler gave them and travel the pipeline as that type.
 *
 * <p>That is a decision rather than a limitation, and the difference matters enough to state: such a
 * failure <em>is</em> observable. A handler placed behind the failing one is invoked, whether or not
 * the failing handler ends the channel as it fails, and that is pinned by a test rather than assumed.
 * The reason not to translate is what a translation would have to claim. This framework did not read
 * the bytes such a handler refused, so calling the peer's behavior a violation would assert
 * something it never checked - and the same handler fails for reasons that are nobody's misbehavior
 * at all, a certificate this end cannot use among them. A wrong family is worse than a foreign type,
 * and a foreign type is still a type: it is caught by catching it, never by reading a message, which
 * is the whole of what the rule above asks for.
 *
 * <p>What this framework refuses itself, it refuses in its own vocabulary. Bytes it identified as
 * whole packets arriving behind an encryption handover are a violation carrying {@code AC3006},
 * whichever read the handover was made in. The remainder - what formed no packet and was no record
 * either - belongs to the handler that was asked to read it. Either way the connection ends, so an
 * application that needs only to know <em>that</em> it ended registers a close listener with
 * {@code Connection.onClose}.
 *
 * <h2>Why this class is not {@code final}</h2>
 *
 * <p>{@link ProtocolDefinitionException} is {@code final} because nothing outside this package
 * constructs one - it is only ever built by {@link CollectedProblems#throwIfAny()}, so there is
 * nothing for a subclass to add. A violation is different: it is thrown by user code, from inside a
 * codec the user wrote, on the decode path. Specializing one there is harmless, because every catch
 * site in the framework catches the family by its declared type rather than by its exact class. That
 * asymmetry - one family closed because nobody outside the package builds it, the other open because
 * user code is expected to throw it - is deliberate, not an oversight.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable once constructed, like any exception here.
 *
 * {@snippet lang=java :
 * // The code is declared once, in Diagnostics, and reused from every place that raises it.
 * if (length > limit) {
 *     throw new ProtocolViolationException(Diagnostics.LENGTH_EXCEEDS_LIMIT,
 *             "A string of " + length + " bytes exceeds the limit of " + limit + ".",
 *             phase, PacketDirection.TO_ACCEPTOR, packetId);
 * }
 *
 * // The same violation, raised before the packet id had been read, says so by carrying no context.
 * throw new ProtocolViolationException(Diagnostics.LENGTH_EXCEEDS_LIMIT, "A string exceeds its limit.");
 * }
 *
 * @author Erik Pförtner
 * @see PacketContext
 * @see PhaseId
 * @see PacketDirection
 * @see de.splatgames.aether.connex.api.connection.Connection#onClose(de.splatgames.aether.connex.api.connection.Connection.CloseListener)
 * @see DiagnosticCode
 * @since 0.1.0
 */
public class ProtocolViolationException extends RuntimeException {

    /**
     * Fixed rather than computed, so that a stream this release itself wrote keeps reading across a
     * change that would otherwise move the computed default value. An earlier round replaced the
     * {@code phase}, {@code direction} and {@code packetId} fields with the single {@link #context}
     * field; that change is covered by a fixed serial version, and it changed nothing a caller
     * observes through {@link #code()} or {@link #context()}.
     *
     * <p>The move of {@link #context}'s type from {@code api.diagnostic} to
     * {@code api.protocol} is not covered the same way. {@link java.io.ObjectInputStream} records a
     * field's declared class by name, so a stream written before that move names a class,
     * {@code de.splatgames.aether.connex.api.diagnostic.PacketContext}, that no longer exists;
     * reading such a stream back at this revision fails with {@code ClassNotFoundException} before
     * {@link #readObject(ObjectInputStream)} ever runs, losing the whole exception rather than only
     * its context. Nothing of this framework has been published yet, so no such stream exists to
     * break - but a stream containing a {@link #context} written before this release does not read
     * here, and a fixed serial version does not change that.
     */
    private static final long serialVersionUID = 1L;

    /**
     * The code naming the kind of violation, so a log line carries a token a developer can search
     * for even when the prose around it does not say enough.
     */
    private final DiagnosticCode code;

    /**
     * The packet this violation was raised for, or {@code null} when the violation was raised before
     * a packet was identified. Held as a nullable field rather than as an {@link Optional} because
     * {@code Optional} is not serializable and this class is; {@link #context()} does the wrapping.
     */
    private final PacketContext context;

    /**
     * Creates a violation that knows no packet.
     *
     * <p>This is the spelling for a violation raised before dispatch, out of a bounded read that has
     * not reached a packet id yet. It carries no phase, no direction and no id, and its message says
     * only what went wrong.
     *
     * @param code    the code naming the kind of violation, from {@link Diagnostics}
     * @param message what the peer did wrong, as a sentence, never blank
     * @throws NullPointerException     if any reference argument is {@code null}
     * @throws IllegalArgumentException if the message is blank
     */
    public ProtocolViolationException(final @NotNull DiagnosticCode code,
                                      final @NotNull String message) {
        super(describe(code, message, null));
        this.code = code;
        this.context = null;
    }

    /**
     * Creates a violation that knows no packet, wrapping the failure that revealed it.
     *
     * <p>The cause is required here for the same reason it is required on the six-argument
     * constructor below: the constructor without it is the spelling for "no cause", and accepting
     * {@code null} as well would give "no cause" two meanings that behave differently the moment
     * something downstream calls {@link #initCause(Throwable)}.
     *
     * @param code    the code naming the kind of violation, from {@link Diagnostics}
     * @param message what the peer did wrong, as a sentence, never blank
     * @param cause   the failure that revealed the violation
     * @throws NullPointerException     if any reference argument, including the cause, is {@code null}
     * @throws IllegalArgumentException if the message is blank
     */
    public ProtocolViolationException(final @NotNull DiagnosticCode code,
                                      final @NotNull String message,
                                      final @NotNull Throwable cause) {
        super(describe(code, message, null), requireCause(cause));
        this.code = code;
        this.context = null;
    }

    /**
     * Creates a violation for the packet that caused it.
     *
     * @param code      the code naming the kind of violation, from {@link Diagnostics}
     * @param message   what the peer did wrong, as a sentence, never blank
     * @param phase     the phase the connection was in when the packet arrived
     * @param direction the direction the packet was traveling
     * @param packetId  the id the packet was registered or received under
     * @throws NullPointerException     if any reference argument is {@code null}
     * @throws IllegalArgumentException if the message is blank
     */
    public ProtocolViolationException(final @NotNull DiagnosticCode code,
                                      final @NotNull String message,
                                      final @NotNull PhaseId phase,
                                      final @NotNull PacketDirection direction,
                                      final int packetId) {
        this(code, message, new PacketContext(phase, direction, packetId));
    }

    /**
     * Creates a violation for the packet that caused it, wrapping the failure that revealed it.
     *
     * <p>Malformed input is usually discovered as a JDK exception first - a buffer running out of
     * readable bytes, a number that will not parse - and this constructor exists so that origin is
     * not lost on its way to becoming a violation. Rethrowing without a cause turns every framing
     * failure into a stack trace that ends at the rethrow rather than at the byte that was actually
     * wrong.
     *
     * <p>The cause is required here, not optional: the five-argument constructor above is the
     * spelling for "no cause", and it leaves the cause unset entirely so a later
     * {@link #initCause(Throwable)} still works. Accepting {@code null} here as well would give "no
     * cause" two different meanings that both report {@link #getCause()} as {@code null} today but
     * behave differently the moment something downstream calls {@code initCause} - one call would
     * succeed and the other would fail with {@code IllegalStateException}, and nothing observable at
     * construction time would have told the caller which one they had. A caller wrapping a cause that
     * happens not to exist should call the five-argument constructor instead.
     *
     * @param code      the code naming the kind of violation, from {@link Diagnostics}
     * @param message   what the peer did wrong, as a sentence, never blank
     * @param phase     the phase the connection was in when the packet arrived
     * @param direction the direction the packet was traveling
     * @param packetId  the id the packet was registered or received under
     * @param cause     the failure that revealed the violation
     * @throws NullPointerException     if any reference argument, including the cause, is {@code null}
     * @throws IllegalArgumentException if the message is blank
     */
    public ProtocolViolationException(final @NotNull DiagnosticCode code,
                                      final @NotNull String message,
                                      final @NotNull PhaseId phase,
                                      final @NotNull PacketDirection direction,
                                      final int packetId,
                                      final @NotNull Throwable cause) {
        this(code, message, new PacketContext(phase, direction, packetId), cause);
    }

    /**
     * Holds the context the two public constructors above assembled, so the assembly is written
     * once. Not public: a caller that holds the three values separately uses those constructors, and
     * one that holds a {@link PacketContext} already has nothing this spelling would add.
     *
     * @param code    the code naming the kind of violation, already known to be non-{@code null}
     * @param message what the peer did wrong, as a sentence
     * @param context the packet the violation was raised for
     */
    private ProtocolViolationException(final @NotNull DiagnosticCode code,
                                       final @NotNull String message,
                                       final @NotNull PacketContext context) {
        super(describe(code, message, context));
        this.code = code;
        this.context = context;
    }

    /**
     * Holds the context and the cause the two public constructors above assembled.
     *
     * @param code    the code naming the kind of violation, already known to be non-{@code null}
     * @param message what the peer did wrong, as a sentence
     * @param context the packet the violation was raised for
     * @param cause   the failure that revealed the violation
     */
    private ProtocolViolationException(final @NotNull DiagnosticCode code,
                                       final @NotNull String message,
                                       final @NotNull PacketContext context,
                                       final @NotNull Throwable cause) {
        super(describe(code, message, context), requireCause(cause));
        this.code = code;
        this.context = context;
    }

    /**
     * Rejects a stream that would otherwise hand back a violation whose {@link #code()} is
     * {@code null} or whose message is blank.
     *
     * <p>This class runs no constructor on the deserialization path, so every check the public
     * constructors apply - {@link #code} non-{@code null}, the message non-blank - is otherwise
     * bypassed: a stream built or edited by hand could hand back a violation whose
     * {@link #code()}, documented as never returning {@code null}, does exactly that. Rejecting
     * that here, rather than trusting the stream, is what keeps {@link #code()} able to promise
     * {@link NotNull} without re-checking it at every call site.
     *
     * @param in the stream to read this violation's fields from
     * @throws IOException            if the underlying stream fails to read
     * @throws ClassNotFoundException if a class named in the stream cannot be found
     * @throws InvalidObjectException if the code is {@code null} or the message is blank
     */
    private void readObject(final ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        if (this.code == null) {
            throw new InvalidObjectException(
                    "A violation must name the diagnostic code it was raised with.");
        }
        if (getMessage() == null || getMessage().isBlank()) {
            throw new InvalidObjectException(
                    "A violation says what the peer did wrong and its message must not be blank.");
        }
    }

    /**
     * Returns the code naming the kind of violation.
     *
     * @return the code the violation was raised with
     */
    public @NotNull DiagnosticCode code() {
        return this.code;
    }

    /**
     * Returns the packet this violation was raised for, or nothing when it was raised before a
     * packet had been identified.
     *
     * <p>This is the one accessor that tells the two cases apart. A violation raised out of a
     * bounded read on the framing path reports {@link Optional#empty()}, because the phase, the
     * direction and the packet id are three things it would have had to invent. A violation raised
     * once dispatch knows the packet reports all three together.
     *
     * @return the phase, the direction and the packet id as one value, or empty when the violation
     * was raised before a packet was known
     */
    public @NotNull Optional<PacketContext> context() {
        return Optional.ofNullable(this.context);
    }

    /**
     * Prepends the code and, where the packet is known, appends its context to the caller's sentence.
     *
     * <p>A violation is logged far more often than it is inspected, and a log line that says what
     * went wrong without a searchable code is a line an operator cannot act on. Building the message
     * in here rather than at every throw site is what keeps every violation rendered the same way,
     * and rendering the code the same way {@link Diagnostic} does keeps the two families readable
     * alike in a log.
     *
     * <p>Without a context the message stops after the sentence. A placeholder would read as an
     * answer, and "the phase was unknown" is a different statement from "this violation was raised
     * before there was a phase to name".
     *
     * @param code    the code naming the kind of violation
     * @param message what the peer did wrong, as a sentence, never blank
     * @param context the packet the violation was raised for, or {@code null} when none is known
     * @return the message with the code, and with the context when there is one
     */
    private static @NotNull String describe(final @NotNull DiagnosticCode code,
                                            final @NotNull String message,
                                            final @Nullable PacketContext context) {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        if (message.isBlank()) {
            throw new IllegalArgumentException(
                    "A violation says what the peer did wrong and its message must not be blank.");
        }
        if (context == null) {
            return code + " " + message;
        }
        return code + " " + message + " (" + context + ")";
    }

    /**
     * Returns the given cause, rejecting {@code null} before it can reach
     * {@link RuntimeException#RuntimeException(String, Throwable)}, which would otherwise accept it
     * silently and foreclose {@link #initCause(Throwable)} for the life of the exception.
     *
     * @param cause the failure that revealed the violation
     * @return the same cause, never {@code null}
     * @throws NullPointerException if the cause is {@code null}
     */
    private static @NotNull Throwable requireCause(final @NotNull Throwable cause) {
        return Objects.requireNonNull(cause, "cause");
    }
}
