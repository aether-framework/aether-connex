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
 * requires nothing of the channel; {@link DispatchMode#EVENT_LOOP}, which handles the phase's
 * packets on the thread that read them; an offload queue limit of
 * {@link #DEFAULT_OFFLOAD_QUEUE_LIMIT} bytes; and no delivery of waiting packets once the connection
 * has ended. Each {@code with} method below replaces exactly one of them and leaves the others where
 * they were, so the order they are written in does not matter and naming one attribute never moves
 * another.
 *
 * <p>Reading it back is the other half: {@link #policy()}, {@link #securityLevel()} and
 * {@link #dispatchMode()}, {@link #offloadQueueLimit()} and {@link #deliversAfterClose()} always
 * answer, for a value that named the attribute and for one that left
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
            UnexpectedPacketPolicy.defaultPolicy(), SecurityLevel.PLAINTEXT, DispatchMode.EVENT_LOOP,
            PhaseAttributes.DEFAULT_OFFLOAD_QUEUE_LIMIT, false);

    /**
     * The offload queue limit of a phase that names none, in bytes: one mebibyte.
     *
     * <p>Enough for a login, a burst of small packets, or a few large ones while the listener waits,
     * and small enough that a server holding many connections in an offloaded phase holds at most
     * this much per connection, plus one frame - see {@link #withOffloadQueueLimit(int)}.
     *
     * @since 0.1.1
     */
    public static final int DEFAULT_OFFLOAD_QUEUE_LIMIT = 1024 * 1024;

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
     * How many bytes of frames one connection may have waiting for this phase's offloaded listener,
     * at least one.
     */
    private final int offloadQueueLimit;

    /**
     * Whether packets of this phase that wait for an offloaded listener are still handed to it once
     * the connection has ended.
     */
    private final boolean deliversAfterClose;

    /**
     * Binds the attributes into one value.
     *
     * <p>Private, so that {@link #defaults()} and the {@code with} methods are the only way to reach
     * a value of this type. That is what lets a fourth attribute be added without any existing call
     * site having to name it.
     *
     * @param policy        what the phase does about a packet it does not expect
     * @param securityLevel what the phase requires of the channel underneath it
     * @param dispatchMode  where the phase's packets are handled
     * @param offloadQueueLimit  how many bytes may wait for an offloaded listener, at least one
     * @param deliversAfterClose whether waiting packets are still delivered once the connection ended
     */
    private PhaseAttributes(final @NotNull UnexpectedPacketPolicy policy,
                            final @NotNull SecurityLevel securityLevel,
                            final @NotNull DispatchMode dispatchMode,
                            final int offloadQueueLimit,
                            final boolean deliversAfterClose) {
        this.policy = policy;
        this.securityLevel = securityLevel;
        this.dispatchMode = dispatchMode;
        this.offloadQueueLimit = offloadQueueLimit;
        this.deliversAfterClose = deliversAfterClose;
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
        return new PhaseAttributes(policy, this.securityLevel, this.dispatchMode, this.offloadQueueLimit,
                this.deliversAfterClose);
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
        return new PhaseAttributes(this.policy, securityLevel, this.dispatchMode, this.offloadQueueLimit,
                this.deliversAfterClose);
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
        return new PhaseAttributes(this.policy, this.securityLevel, dispatchMode, this.offloadQueueLimit,
                this.deliversAfterClose);
    }

    /**
     * Returns these attributes with another offload queue limit and everything else unchanged.
     *
     * <p>A phase declared {@link DispatchMode#ORDERED_OFFLOAD} hands each packet to a thread of the
     * connection's own while the event loop reads on, so packets wait while the listener works. Two
     * limits bound what one connection may have waiting: 8,192 packets, and this many bytes, counted
     * as the length of the frames the packets were decoded from. A packet that would take the
     * connection past either limit is refused with {@code AC4013} and the connection is closed. A
     * packet that arrives while nothing waits is always accepted, so a frame larger than the limit is
     * not refused for its size alone: what one connection holds is at most this limit plus one frame.
     *
     * <p>The bytes of a frame are what the peer sent, not what the decoded packet weighs on the heap,
     * which depends on the packet's own fields. Choose the limit with that in mind. A phase on the
     * event loop has no such queue. The limit applies there too, to a plaintext phase with a declared
     * transition into a phase declared {@code ENCRYPTED}: the frames it holds back during a pause, up
     * to all further frames of one read from the socket, count against it in either dispatch mode, so
     * such a phase needs a limit of at least the largest read it is to accept. Frames held back behind
     * a move into such a phase that {@code requestPhase} or {@code sendAndRequestPhase} asked for and
     * that is not made yet count against the limit of the phase the connection is still in. A frame
     * held back counts as its length, and an empty frame as one byte. Packets of an offloaded phase
     * that a move into such a phase takes back from the offload thread are counted in one sum with
     * the frames held back, against the limit of the phase the connection is in when a further frame
     * would be held. When packets of several offloaded phases wait at the same time, they are counted
     * together, against the limit of the phase the new packet arrived in.
     *
     * {@snippet lang=java :
     * // A login that waits for a database: a handful of small packets is all an honest peer sends.
     * PhaseAttributes login = PhaseAttributes.defaults()
     *         .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
     *         .withOffloadQueueLimit(16 * 1024);
     * login.offloadQueueLimit();   // 16384
     * }
     *
     * @param offloadQueueLimit how many bytes of frames one connection may have waiting for this
     *                          phase's offloaded listener, at least one
     * @return a value carrying that limit and everything else of this one
     * @throws IllegalArgumentException if the limit is below one
     * @since 0.1.1
     */
    public @NotNull PhaseAttributes withOffloadQueueLimit(final int offloadQueueLimit) {
        if (offloadQueueLimit < 1) {
            throw new IllegalArgumentException("An offload queue limit is at least one byte, but "
                    + offloadQueueLimit + " was given.");
        }
        return new PhaseAttributes(this.policy, this.securityLevel, this.dispatchMode, offloadQueueLimit,
                this.deliversAfterClose);
    }

    /**
     * Returns these attributes with packets that wait for an offloaded listener delivered, or
     * skipped, once the connection has ended, and everything else unchanged.
     *
     * <p>By default, a packet of a phase declared {@link DispatchMode#ORDERED_OFFLOAD} that still
     * waits for its listener when the connection ends is skipped: the listener is not called for it.
     * A connection has ended when the application called
     * {@link de.splatgames.aether.connex.api.connection.Connection#close()}, when Connex closed it
     * for a violation, or when the channel was closed by the peer or the network. A packet whose
     * listener is already running is not affected; the listener finishes.
     *
     * <p>The rule covers a complete packet that the peer sent right before it closed. The event loop
     * can read the peer's end before the offload thread has taken the packet, also when that thread
     * has nothing else to do, so whether such a packet reaches its listener depends on timing. A
     * protocol whose last packet must arrive lets the peer wait for an answer before it closes, or
     * declares {@code true} here.
     *
     * <p>{@code true} asks for the behaviour of 0.1.0, in which every packet that was handed over is
     * delivered, also after the end. Use it for packets that must not be lost once read, such as
     * readings that are stored without an answer, and only in a phase that a peer reaches after it
     * has been let in: every waiting packet is then handled even though nobody can answer it. A phase
     * on the event loop never delivers a packet after {@code close()}, and the value is ignored there.
     *
     * {@snippet lang=java :
     * // Readings are stored even if the station has already left again.
     * PhaseAttributes reporting = PhaseAttributes.defaults()
     *         .withDispatchMode(DispatchMode.ORDERED_OFFLOAD)
     *         .withDeliveryAfterClose(true);
     * reporting.deliversAfterClose();   // true
     * }
     *
     * @param deliversAfterClose {@code true} to deliver waiting packets after the connection ended,
     *                           {@code false} to skip them
     * @return a value carrying that choice and everything else of this one
     * @since 0.1.1
     */
    public @NotNull PhaseAttributes withDeliveryAfterClose(final boolean deliversAfterClose) {
        return new PhaseAttributes(this.policy, this.securityLevel, this.dispatchMode, this.offloadQueueLimit,
                deliversAfterClose);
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
     * Returns how many bytes of frames one connection may have waiting for this phase's offloaded
     * listener.
     *
     * @return the limit this value carries, which is {@link #DEFAULT_OFFLOAD_QUEUE_LIMIT} unless one
     * was named
     * @see #withOffloadQueueLimit(int)
     * @since 0.1.1
     */
    public int offloadQueueLimit() {
        return this.offloadQueueLimit;
    }

    /**
     * Returns whether packets of this phase that wait for an offloaded listener are still delivered
     * once the connection has ended.
     *
     * @return the choice this value carries, which is {@code false} unless one was named
     * @see #withDeliveryAfterClose(boolean)
     * @since 0.1.1
     */
    public boolean deliversAfterClose() {
        return this.deliversAfterClose;
    }

    /**
     * Returns whether the other object carries the same attributes.
     *
     * <p>How far a policy compares is the policy's own business:
     * {@link UnexpectedPacketPolicy#close()} and {@link UnexpectedPacketPolicy#drop()} are
     * singletons, while {@link UnexpectedPacketPolicy#custom(UnexpectedPacketPolicy.Callback)}
     * compares by the callback it holds, so two values built from two separately written lambdas are
     * not equal.
     *
     * @param other the object to compare against
     * @return {@code true} if the other object carries an equal policy, the same security level, the
     * same dispatch mode, the same offload queue limit and the same choice about delivery after close
     */
    @Override
    public boolean equals(final @Nullable Object other) {
        if (this == other) {
            return true;
        }
        return other instanceof final PhaseAttributes that
                && this.policy.equals(that.policy)
                && this.securityLevel == that.securityLevel
                && this.dispatchMode == that.dispatchMode
                && this.offloadQueueLimit == that.offloadQueueLimit
                && this.deliversAfterClose == that.deliversAfterClose;
    }

    /**
     * Returns a hash code consistent with {@link #equals(Object)}.
     *
     * @return a hash over every attribute
     */
    @Override
    public int hashCode() {
        return Objects.hash(this.policy, this.securityLevel, this.dispatchMode, this.offloadQueueLimit,
                this.deliversAfterClose);
    }

    /**
     * Returns the attributes as one line, for a diagnostic or a log line that has to name what a
     * phase was declared with.
     *
     * <p>The offload queue limit and the delivery after close are named only when they differ from
     * their defaults, so a phase that names neither reads as it did in 0.1.0.
     *
     * @return the policy, the security level and the dispatch mode this value carries, and the other
     * attributes where they are not at their defaults
     */
    @Override
    public @NotNull String toString() {
        final StringBuilder line = new StringBuilder("PhaseAttributes[policy=").append(this.policy)
                .append(", securityLevel=").append(this.securityLevel)
                .append(", dispatchMode=").append(this.dispatchMode);
        if (this.offloadQueueLimit != DEFAULT_OFFLOAD_QUEUE_LIMIT) {
            line.append(", offloadQueueLimit=").append(this.offloadQueueLimit);
        }
        if (this.deliversAfterClose) {
            line.append(", deliversAfterClose=true");
        }
        return line.append(']').toString();
    }
}
