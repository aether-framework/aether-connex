package de.splatgames.aether.connex.api.protocol;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InvalidObjectException;
import java.io.ObjectInputStream;
import java.io.Serializable;
import java.util.Objects;

/**
 * The identity of a protocol phase, such as {@code handshake}, {@code login} or {@code play}.
 *
 * <p>A connection sits in exactly one phase at a time, and packets are registered per phase and per
 * direction. This type is the name of such a phase and nothing more: it is what a definition
 * declares, what a registration is filed under and what a
 * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} names when a
 * packet arrives where it was not expected.
 *
 * <h2>Identity is the name</h2>
 *
 * <p>Two identities created independently for the same name are equal, so a phase can be named at
 * the point it is used without threading a shared constant through every call site. The natural
 * order is the name's, which makes it consistent with equality and makes any report that lists
 * phases list them in the same order on two runs.
 *
 * <p>A phase identity is deliberately not a position in a table. A name is chosen by a developer
 * and the same name may appear in two unrelated protocols; an index is only meaningful inside one
 * frozen protocol, and is assigned there.
 *
 * <h2>Names</h2>
 *
 * <p>A name is non-empty and contains no whitespace, no control character, no character of Unicode
 * category {@code Cf} (format) and no unpaired UTF-16 surrogate. Whitespace is rejected under both
 * {@link Character#isWhitespace(char)} and {@link Character#isSpaceChar(char)}, because the first
 * does not cover every code point that renders as a blank - {@code U+00A0} (no-break space),
 * {@code U+2007} (figure space) and {@code U+202F} (narrow no-break space) all pass
 * {@code isWhitespace} yet are invisible padding a developer reading a diagnostic cannot tell apart
 * from an ordinary space. A format character is rejected for the same reason and one worse: a
 * zero-width space ({@code U+200B}) and a byte order mark ({@code U+FEFF}) print as nothing at all,
 * and a right-to-left override ({@code U+202E}) prints by reversing every character after it, which
 * reverses the rest of any log line the name is written into. An unpaired surrogate is
 * rejected because it has no character to render at all: two phase names that differ only in an
 * unpaired surrogate would print identically and a developer could not tell them apart by reading
 * either one. All of these are refused rather than tolerated because a phase name is written into
 * diagnostics and log lines, where a name carrying one of them breaks or misleads the report that
 * quotes it. A rejected name is a mistake in an argument rather than a protocol definition error, so
 * it is refused with the JDK's own {@link IllegalArgumentException}.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and therefore safe to share between threads and to hold in a static field.
 *
 * {@snippet lang=java :
 * PhaseId login = PhaseId.of("login");
 * PhaseId play = PhaseId.of("play");
 *
 * login.equals(PhaseId.of("login")); // true, the name is the identity
 * login.compareTo(play);             // negative, "login" sorts before "play"
 * login.name();                      // "login"
 * }
 *
 * @author Erik Pförtner
 * @see PacketDirection
 * @since 0.1.0
 */
public final class PhaseId implements Comparable<PhaseId>, Serializable {

    /**
     * Fixed rather than computed, so a stream written by an earlier release still reads: this round
     * added the {@link #readObject(ObjectInputStream)} method below, which changes the computed
     * default value without changing anything about what a {@code PhaseId} is.
     */
    private static final long serialVersionUID = 1L;

    /**
     * The name this phase was created under, which is both its identity and everything a
     * diagnostic prints about it. Validated on the way in and on the way back off a stream,
     * because a name that reads as another name is a phase a developer cannot tell apart.
     */
    private final String name;

    /**
     * Binds the identity to its name.
     *
     * <p>Private because {@link #of(String)} and {@link #readObject(ObjectInputStream)} are the two
     * ways a {@code PhaseId} comes into being and both validate first. A public constructor would be a
     * third way in, and the one that skipped {@link #validate(String)}.
     *
     * @param name the phase name, already validated
     */
    private PhaseId(final @NotNull String name) {
        this.name = name;
    }

    /**
     * Returns the identity of the phase with the given name.
     *
     * @param name the phase name, non-empty and free of whitespace, control characters and unpaired
     *             surrogates
     * @return the identity of that phase
     * @throws NullPointerException     if the name is {@code null}
     * @throws IllegalArgumentException if the name is empty, contains whitespace, a control
     *                                  character, a format character or an unpaired surrogate
     */
    public static @NotNull PhaseId of(final @NotNull String name) {
        Objects.requireNonNull(name, "name");
        validate(name);
        return new PhaseId(name);
    }

    /**
     * Applies every check {@link #of(String)} applies, so the same rule holds for a name typed by a
     * developer and for a name arriving through {@link #readObject(ObjectInputStream)}.
     *
     * @param name the phase name to validate, already known to be non-{@code null}
     * @throws IllegalArgumentException if the name is empty, contains whitespace, a control
     *                                  character, a format character or an unpaired surrogate
     */
    private static void validate(final @NotNull String name) {
        if (name.isEmpty()) {
            throw new IllegalArgumentException("A phase name must not be empty.");
        }
        for (int index = 0; index < name.length(); ) {
            final int codePoint = name.codePointAt(index);
            if (codePoint <= Character.MAX_VALUE && Character.isSurrogate((char) codePoint)) {
                throw new IllegalArgumentException(
                        "A phase name must not contain an unpaired surrogate, but \"" + name
                                + "\" has one at index " + index + ".");
            }
            if (Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)
                    || Character.isISOControl(codePoint)) {
                throw new IllegalArgumentException(
                        "A phase name must not contain whitespace or control characters, but \""
                                + name + "\" has one at index " + index + ".");
            }
            if (Character.getType(codePoint) == Character.FORMAT) {
                throw new IllegalArgumentException(
                        "A phase name must not contain a format character, but \"" + name
                                + "\" has one at index " + index + ".");
            }
            index += Character.charCount(codePoint);
        }
    }

    /**
     * Re-applies every check {@link #of(String)} applies before this identity is allowed to exist.
     *
     * <p>A plain final class runs no constructor on the deserialization path, so every check inside
     * {@link #of(String)} is otherwise bypassed: a stream built or edited by hand could hand back a
     * {@code PhaseId} whose name is {@code null}, contains whitespace or a format character. Rejecting
     * that here, rather than trusting the stream, is what keeps every other method on this class able
     * to assume a validated name without re-checking it.
     *
     * @param in the stream to read this identity's fields from
     * @throws IOException            if the underlying stream fails to read
     * @throws ClassNotFoundException if a class named in the stream cannot be found
     * @throws InvalidObjectException if the name is {@code null} or fails a check {@link #of(String)}
     *                                applies
     */
    private void readObject(final ObjectInputStream in) throws IOException, ClassNotFoundException {
        in.defaultReadObject();
        if (this.name == null) {
            throw new InvalidObjectException("A phase name must not be null.");
        }
        try {
            validate(this.name);
        } catch (final IllegalArgumentException invalid) {
            throw new InvalidObjectException(invalid.getMessage());
        }
    }

    /**
     * Returns the name this identity is the identity of.
     *
     * @return the phase name, never empty
     */
    public @NotNull String name() {
        return this.name;
    }

    /**
     * Compares by name, which is what equality is on, so the order is consistent with equals.
     *
     * @param other the identity to compare against
     * @return a negative number, zero or a positive number as this name sorts before, with or
     * after the other
     * @throws NullPointerException if the other identity is {@code null}
     */
    @Override
    public int compareTo(final @NotNull PhaseId other) {
        return this.name.compareTo(other.name);
    }

    /**
     * Returns whether the other object is a phase identity with the same name.
     *
     * @param other the object to compare against
     * @return {@code true} if the other object is a phase identity with the same name
     */
    @Override
    public boolean equals(final @Nullable Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof PhaseId identity && this.name.equals(identity.name);
    }

    /**
     * Returns the hash of the name, so that equal identities hash alike.
     *
     * @return the hash code of the name
     */
    @Override
    public int hashCode() {
        return this.name.hashCode();
    }

    /**
     * Returns the name, so a phase interpolated into a message reads as the name a developer chose.
     *
     * @return the phase name
     */
    @Override
    public @NotNull String toString() {
        return this.name;
    }
}
