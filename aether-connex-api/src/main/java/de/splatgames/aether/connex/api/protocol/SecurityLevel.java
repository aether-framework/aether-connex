package de.splatgames.aether.connex.api.protocol;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * What a phase requires of the channel underneath it.
 *
 * <p>A phase declares one of these among its {@link PhaseAttributes}, and it is a requirement
 * rather than a description: a phase declared {@link #ENCRYPTED} says that a connection has no
 * business reading its packets off a channel nothing is protecting. Where that protection comes
 * from is not stated here and is never stated by this module - this framework decides where in a
 * connection's life encryption begins, and an audited implementation decides how it works.
 *
 * <h2>Why two levels and not a number</h2>
 *
 * <p>The set is closed and named, because the question a phase answers is closed: either the
 * channel is protected or it is not. A cipher suite, a key length or a protocol version would be a
 * description of how, which is exactly the decision this framework does not make and does not
 * record. Naming the two also makes a definition readable at the declaration -
 * {@code declarePhase(play, PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))}
 * says what a boolean flag would leave to the parameter name.
 *
 * <h2>The order, and where it is used</h2>
 *
 * <p>{@link #isAtLeast(SecurityLevel)} is the relation this framework means, and it is what a
 * protocol definition is checked against: a transition whose target phase requires less than the
 * phase it is left from is a definition error, reported as {@code AC1018}. A connection that has
 * reached a protected channel does not go back to reading packets in the clear, and a definition
 * saying it may is a mistake in the definition rather than something a peer could cause.
 *
 * <p>The constants are declared weakest first, so the enum's own {@link #compareTo} agrees with
 * {@code isAtLeast}. That agreement is a property of this declaration rather than a promise of the
 * type, which is why the strength is carried by a field of its own and pinned by a test: a constant
 * inserted in the middle would otherwise silently change what every comparison means.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Enum constants are immutable and safe to share between threads and to hold in a static field.
 *
 * {@snippet lang=java :
 * // What a handshake phase asks for, and what the phase after it asks for.
 * SecurityLevel handshake = SecurityLevel.PLAINTEXT;
 * SecurityLevel play = SecurityLevel.ENCRYPTED;
 *
 * play.isAtLeast(handshake);       // true, entering play asks for more than leaving handshake did
 * handshake.isAtLeast(play);       // false, and AC1018 is what a definition writing it that way gets
 * handshake.isAtLeast(handshake);  // true, staying at one level is not a step down
 * }
 *
 * @author Erik Pförtner
 * @see PhaseId
 * @since 0.1.0
 */
public enum SecurityLevel {

    /**
     * The channel is whatever the transport made it, and this phase requires nothing of it.
     *
     * <p>What every phase gets when its declaration names no level of its own. A phase at this
     * level is not promised to be unencrypted - a connection may well have been protected before it
     * ever reached this phase - it is promised nothing either way.
     */
    PLAINTEXT(0),

    /**
     * This phase requires a channel an audited implementation has taken over.
     *
     * <p>Declaring it is how a definition says that the packets of this phase are not to be read or
     * written in the clear. It says nothing about which algorithm, which library or which handshake
     * produced that channel, and this module never learns any of the three.
     */
    ENCRYPTED(1);

    /**
     * How much this level asks for, compared against the same field on another constant.
     *
     * <p>Written down rather than read off {@link #ordinal()}, so that the order this framework
     * compares by is a statement in the source instead of a consequence of where a constant happens
     * to sit. A constant inserted between the two above renumbers every ordinal after it and would
     * silently redefine {@link #isAtLeast(SecurityLevel)}; it cannot silently redefine this.
     */
    private final int strength;

    /**
     * Binds a level to how much it asks for.
     *
     * @param strength how much this level asks for, larger meaning more
     */
    SecurityLevel(final int strength) {
        this.strength = strength;
    }

    /**
     * Returns whether this level asks for at least as much as another.
     *
     * <p>Reflexive: a level is always at least itself, so a transition between two phases at one
     * level is not a downgrade and a phase that may follow itself is never reported.
     *
     * @param other the level to compare against
     * @return {@code true} if this level asks for as much as the other or more
     * @throws NullPointerException if the other level is {@code null}
     */
    public boolean isAtLeast(final @NotNull SecurityLevel other) {
        Objects.requireNonNull(other, "other");
        return this.strength >= other.strength;
    }
}
