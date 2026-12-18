package de.splatgames.aether.connex.api.protocol;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Everything a phase declares about itself apart from its name: what it does about a packet it does
 * not expect, what it requires of the channel underneath it, and where its packets are handled.
 *
 * <p>One value rather than a parameter per attribute, because a phase declaration takes any
 * combination of them and a parameter per attribute costs a method per combination. Three optional
 * attributes are eight of those, four are sixteen, and every one of them has to be written, read and
 * documented before anybody has declared a single phase with it. Here a phase names the attributes
 * it cares about and says nothing about the rest, and a fourth attribute costs one method on this
 * type rather than doubling the ones on
 * {@link de.splatgames.aether.connex.api.registry.PacketRegistry}.
 *
 * <h2>What a phase that names nothing gets</h2>
 *
 * <p>{@link #defaults()} is the starting point and it is also the whole declaration of a phase that
 * asks for nothing in particular: {@link UnexpectedPacketPolicy#defaultPolicy()}, which closes the
 * connection on a packet the phase does not register; {@link SecurityLevel#PLAINTEXT}, which
 * requires nothing of the channel; and {@link DispatchMode#EVENT_LOOP}, which handles the phase's
 * packets on the thread that read them. Each {@code with} method below replaces exactly one of the
 * three and leaves the other two where they were, so the order they are written in does not matter
 * and naming one attribute never moves another.
 *
 * <p>Reading it back is the other half: {@link #policy()}, {@link #securityLevel()} and
 * {@link #dispatchMode()} always answer, for a value that named the attribute and for one that left
 * it alone. There is no "unset" to handle - an attribute nobody named is at its default rather than
 * absent, which is why nothing here is {@code null} and why a caller written before an attribute
 * existed keeps meaning what it meant once one is added.
 *
 * <h2>Why this is not a record</h2>
 *
 * <p>A record's canonical constructor is public wherever the record is, so a caller could write the
 * three attributes out positionally - and a fourth component added later would break every one of
 * those call sites, which is the one thing this shape exists to prevent. The constructor here is
 * private and {@link #defaults()} is the only way in, so the surface a caller depends on cannot grow
 * an argument.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Immutable, and safe to share between threads and to hold in a static field. Every {@code with}
 * method returns a new value and changes nothing about the one it was called on.
 *
 * {@snippet lang=java :
 * // A phase that asks for nothing in particular.
 * PhaseAttributes handshake = PhaseAttributes.defaults();
 * handshake.policy();          // close
 * handshake.securityLevel();   // PLAINTEXT
 * handshake.dispatchMode();    // EVENT_LOOP
 *
 * // A phase that reads packets off a protected channel and answers them off the event loop,
 * // tolerating an id it does not register instead of closing on it.
 * PhaseAttributes play = PhaseAttributes.defaults()
 *         .withPolicy(UnexpectedPacketPolicy.drop())
 *         .withSecurityLevel(SecurityLevel.ENCRYPTED)
 *         .withDispatchMode(DispatchMode.ORDERED_OFFLOAD);
 *
 * // Naming one attribute leaves the other two alone.
 * PhaseAttributes secured = PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED);
 * secured.policy();            // still close
 * secured.dispatchMode();      // still EVENT_LOOP
 * }
 *
 * @author Erik Pförtner
 * @see PhaseId
 * @see de.splatgames.aether.connex.api.registry.PacketRegistry#declarePhase(PhaseId, PhaseAttributes)
 * @since 0.1.0
 */
public final class PhaseAttributes {

    /**
     * The value every phase declaration starts from, held once because it carries no state a caller
     * put there and every phase that names nothing wants the same one.
     */
    private static final PhaseAttributes DEFAULTS = new PhaseAttributes(
            UnexpectedPacketPolicy.defaultPolicy(), SecurityLevel.PLAINTEXT, DispatchMode.EVENT_LOOP);

    /**
     * What the phase does about a packet arriving under an id it registers nothing for.
     */
    private final UnexpectedPacketPolicy policy;

    /**
     * What the phase requires of the channel its packets travel over.
     */
    private final SecurityLevel securityLevel;

    /**
     * Where the phase's packets are handled once they have been decoded.
     */
    private final DispatchMode dispatchMode;

    /**
     * Binds the three attributes into one value.
     *
     * <p>Private, so that {@link #defaults()} and the {@code with} methods are the only way to reach
     * a value of this type. That is what lets a fourth attribute be added without any existing call
     * site having to name it.
     *
     * @param policy        what the phase does about a packet it does not expect
     * @param securityLevel what the phase requires of the channel underneath it
     * @param dispatchMode  where the phase's packets are handled
     */
    private PhaseAttributes(final @NotNull UnexpectedPacketPolicy policy,
                            final @NotNull SecurityLevel securityLevel,
                            final @NotNull DispatchMode dispatchMode) {
        this.policy = policy;
        this.securityLevel = securityLevel;
        this.dispatchMode = dispatchMode;
    }

    /**
     * Returns the attributes a phase gets when its declaration names none of them.
     *
     * <p>Closing the connection on a packet it does not expect, requiring nothing of the channel
     * underneath it, and handling its packets on the connection's own event loop. This is the value
     * every other one is built from: a phase that wants one attribute of its own names that one here
     * and inherits the rest.
     *
     * @return the default attributes, the same instance on every call because the value has no
     * state a caller put there
     */
    public static @NotNull PhaseAttributes defaults() {
        return DEFAULTS;
    }

    /**
     * Returns these attributes with another policy and everything else unchanged.
     *
     * @param policy what the phase does about a packet arriving under an id it registers nothing for
     * @return a value carrying that policy, this security level and this dispatch mode
     * @throws NullPointerException if the policy is {@code null}
     */
    public @NotNull PhaseAttributes withPolicy(final @NotNull UnexpectedPacketPolicy policy) {
        Objects.requireNonNull(policy, "policy");
        return new PhaseAttributes(policy, this.securityLevel, this.dispatchMode);
    }

    /**
     * Returns these attributes with another security level and everything else unchanged.
     *
     * <p>A requirement the definition writes down rather than an observation about any connection:
     * a transition into a phase requiring less than the phase it is left from reports
     * {@code AC1018} when the definition is built, and the fix is to raise the entered phase's level
     * or to remove the transition.
     *
     * @param securityLevel what the phase requires of the channel its packets travel over
     * @return a value carrying this policy, that security level and this dispatch mode
     * @throws NullPointerException if the security level is {@code null}
     */
    public @NotNull PhaseAttributes withSecurityLevel(final @NotNull SecurityLevel securityLevel) {
        Objects.requireNonNull(securityLevel, "securityLevel");
        return new PhaseAttributes(this.policy, securityLevel, this.dispatchMode);
    }

    /**
     * Returns these attributes with another dispatch mode and everything else unchanged.
     *
     * <p>{@link DispatchMode#ORDERED_OFFLOAD} is what lifts the rule that a listener must not block,
     * for this phase alone, at the cost of a thread handover per packet.
     *
     * @param dispatchMode where the phase's packets are handled once they have been decoded
     * @return a value carrying this policy, this security level and that dispatch mode
     * @throws NullPointerException if the dispatch mode is {@code null}
     */
    public @NotNull PhaseAttributes withDispatchMode(final @NotNull DispatchMode dispatchMode) {
        Objects.requireNonNull(dispatchMode, "dispatchMode");
        return new PhaseAttributes(this.policy, this.securityLevel, dispatchMode);
    }

    /**
     * Returns what the phase does about a packet arriving under an id it registers nothing for.
     *
     * @return the policy this value carries, which is {@link UnexpectedPacketPolicy#defaultPolicy()}
     * unless one was named
     */
    public @NotNull UnexpectedPacketPolicy policy() {
        return this.policy;
    }

    /**
     * Returns what the phase requires of the channel its packets travel over.
     *
     * @return the security level this value carries, which is {@link SecurityLevel#PLAINTEXT} unless
     * one was named
     */
    public @NotNull SecurityLevel securityLevel() {
        return this.securityLevel;
    }

    /**
     * Returns where the phase's packets are handled once they have been decoded.
     *
     * @return the dispatch mode this value carries, which is {@link DispatchMode#EVENT_LOOP} unless
     * one was named
     */
    public @NotNull DispatchMode dispatchMode() {
        return this.dispatchMode;
    }

    /**
     * Returns whether the other object carries the same three attributes.
     *
     * <p>How far a policy compares is the policy's own business:
     * {@link UnexpectedPacketPolicy#close()} and {@link UnexpectedPacketPolicy#drop()} are
     * singletons, while {@link UnexpectedPacketPolicy#custom(UnexpectedPacketPolicy.Callback)}
     * compares by the callback it holds, so two values built from two separately written lambdas are
     * not equal.
     *
     * @param other the object to compare against
     * @return {@code true} if the other object carries an equal policy, the same security level and
     * the same dispatch mode
     */
    @Override
    public boolean equals(final @Nullable Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof final PhaseAttributes that
                && this.policy.equals(that.policy)
                && this.securityLevel == that.securityLevel
                && this.dispatchMode == that.dispatchMode;
    }

    /**
     * Returns a hash code consistent with {@link #equals(Object)}.
     *
     * @return a hash over the policy, the security level and the dispatch mode
     */
    @Override
    public int hashCode() {
        return Objects.hash(this.policy, this.securityLevel, this.dispatchMode);
    }

    /**
     * Returns the three attributes as one line, for a diagnostic or a log line that has to name what
     * a phase was declared with.
     *
     * @return the policy, the security level and the dispatch mode this value carries
     */
    @Override
    public @NotNull String toString() {
        return "PhaseAttributes[policy=" + this.policy + ", securityLevel=" + this.securityLevel
                + ", dispatchMode=" + this.dispatchMode + "]";
    }
}
