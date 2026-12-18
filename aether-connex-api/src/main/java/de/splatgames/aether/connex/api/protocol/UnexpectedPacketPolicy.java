package de.splatgames.aether.connex.api.protocol;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * What happens to a packet that arrives in a phase and direction where it is not registered.
 *
 * <p>A connection sits in exactly one phase at a time and packets are registered per phase and per
 * direction, so an id that resolves to nothing in the current phase is not a packet this connection
 * is willing to read. There are three answers and no more: {@linkplain #close() close the
 * connection}, {@linkplain #drop() drop the packet}, or {@linkplain #custom(Callback) hand it to a
 * callback}. {@linkplain #defaultPolicy() Closing is the default}, which is what a phase gets when
 * it names no policy of its own.
 *
 * <p>There is deliberately no fourth answer that delivers the packet anyway. A lenient mode would
 * undo the whole point of the phase model: a packet nobody registered has no codec, so there is
 * nothing to decode it into and no listener that declared itself willing to receive it. The set is
 * closed by {@code sealed} rather than by documentation, so a fourth case cannot be introduced from
 * outside this file at compile time, at class-load time or through a dynamic proxy.
 *
 * <h2>What the callback is told, and what it is not</h2>
 *
 * <p>A {@link Callback} receives a {@link PacketContext} - the phase, the direction and the id -
 * and nothing else. It is not handed the buffer, the bytes that remain in the frame, the channel or
 * anything Netty owns. The id is what established the packet is unexpected, so there is no codec
 * and no decoded packet to pass on; the only other thing in existence at that moment is a run of
 * bytes whose length nobody has bounded, and handing that to a callback would be the unbounded read
 * this framework does not have, arriving through a parameter instead of through a method.
 *
 * <p>The escape hatch for someone who genuinely needs those bytes is a handler installed in the
 * pipeline's reserved slot, downstream of the framework's own framing and ahead of its decoding.
 * That is what the slot is for, and reaching for it is a decision rather than a convenience: by the
 * time a handler there sees a frame, the frame's own length has already been checked against the
 * configured maximum, but nothing inside that frame has - no field length, no count, no nested
 * structure - so a handler there has left the part of the framework that enforces limits on what is
 * inside a frame and is responsible for its own.
 *
 * <h2>Where a policy is consulted</h2>
 *
 * <p>After the packet id has been read and before anything is decoded. The id is what establishes
 * there is nothing to decode, so a policy cannot be consulted earlier; consulting it later would
 * mean decoding a packet the policy may be about to drop.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every case is immutable and safe to share between connections. A {@link Callback} is supplied
 * by the user and is called on the connection's event loop, so it must not block, and it must be
 * safe to call from more than one event loop if the same policy is shared by more than one
 * connection.
 *
 * {@snippet lang=java :
 * // The default, spelled out. A peer that speaks out of turn is a peer to stop talking to.
 * UnexpectedPacketPolicy strict = UnexpectedPacketPolicy.close();
 *
 * // A phase that expects stragglers from a version it no longer serves.
 * UnexpectedPacketPolicy tolerant = UnexpectedPacketPolicy.drop();
 *
 * // Count them, then decide out of band. The callback is told which packet and nothing more.
 * UnexpectedPacketPolicy counted = UnexpectedPacketPolicy.custom(context -> {
 *     log.warn("Unexpected packet: {}", context);
 *     rejections.increment(context.phase(), context.packetId());
 * });
 * }
 *
 * @author Erik Pförtner
 * @see PacketContext
 * @see PhaseId
 * @see PacketDirection
 * @since 0.1.0
 */
public sealed interface UnexpectedPacketPolicy
        permits UnexpectedPacketPolicy.Close, UnexpectedPacketPolicy.Drop, UnexpectedPacketPolicy.Custom {

    /**
     * Returns the policy that closes the connection.
     *
     * <p>A peer sending a packet the current phase does not register is either speaking a different
     * protocol, running a version this one no longer serves, or probing. None of the three is a
     * conversation worth continuing, which is why this is also {@link #defaultPolicy()}.
     *
     * @return the closing policy, the same instance on every call
     */
    static @NotNull UnexpectedPacketPolicy close() {
        return Close.INSTANCE;
    }

    /**
     * Returns the policy that discards the packet and reads on.
     *
     * <p>The whole frame is discarded rather than a number of bytes being skipped, so the stream
     * stays in step no matter what the discarded frame contained. Choosing this means a peer can
     * send whatever it likes, as often as it likes, at the cost of one frame's decoding each time -
     * a trade worth making for a phase that genuinely expects stragglers and worth refusing for one
     * that does not.
     *
     * @return the dropping policy, the same instance on every call
     */
    static @NotNull UnexpectedPacketPolicy drop() {
        return Drop.INSTANCE;
    }

    /**
     * Returns a policy that hands the packet's context to the given callback.
     *
     * <p>The callback decides what to do out of band: log it, count it, close the connection
     * through whatever handle the application already holds. It is told which packet and nothing
     * more, for the reason this type's own documentation gives.
     *
     * @param callback what to do about a packet no phase expected
     * @return a policy that calls that callback
     * @throws NullPointerException if the callback is {@code null}
     */
    static @NotNull UnexpectedPacketPolicy custom(final @NotNull Callback callback) {
        Objects.requireNonNull(callback, "callback");
        return new Custom(callback);
    }

    /**
     * Returns the policy a phase gets when it names none, which is {@link #close()}.
     *
     * <p>Written as its own accessor rather than left for each caller to remember, so that "what
     * happens when nobody said" has one answer in the framework instead of one per place that has
     * to supply a fallback.
     *
     * @return the closing policy, the same instance {@link #close()} returns
     */
    static @NotNull UnexpectedPacketPolicy defaultPolicy() {
        return close();
    }

    /**
     * What a policy built by {@link UnexpectedPacketPolicy#custom(Callback)} does about a packet no
     * phase expected.
     *
     * <p>Implemented by the user, called by the framework on the connection's event loop. It must
     * not block: everything a rejection needs to trigger that takes time - a database write, an
     * HTTP call, a rate limiter that sleeps - belongs on an executor the callback hands the work
     * to, not on the loop the callback runs on.
     *
     * <p>An exception thrown from here is not swallowed. It leaves
     * {@link UnexpectedPacketPolicy.Custom#handle(PacketContext)} as it was thrown, and what the
     * engine does with it is the engine's decision to document; what this type promises is that the
     * exception is not quietly absorbed by the value that holds the callback.
     *
     * {@snippet lang=java :
     * UnexpectedPacketPolicy policy = UnexpectedPacketPolicy.custom(
     *         context -> log.warn("Unexpected packet in {}: {}", context.phase(), context));
     * }
     *
     * @author Erik Pförtner
     * @see UnexpectedPacketPolicy#custom(Callback)
     * @since 0.1.0
     */
    @FunctionalInterface
    interface Callback {

        /**
         * Called with the packet no phase expected.
         *
         * @param context the phase the connection was in, the direction the packet traveled and
         *                the id it arrived under
         */
        void onUnexpectedPacket(@NotNull PacketContext context);
    }

    /**
     * The case that closes the connection.
     *
     * <p>Has no state, so there is one instance and {@link UnexpectedPacketPolicy#close()} is the
     * only way to obtain it. Named as a type rather than kept anonymous so that the engine can
     * match on it in a {@code switch} the compiler proves exhaustive.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Stateless, and therefore safe to share between connections and threads.
     *
     * {@snippet lang=java :
     * switch (policy) {
     *     case UnexpectedPacketPolicy.Close ignored -> connection.close();
     *     case UnexpectedPacketPolicy.Drop ignored -> { }
     *     case UnexpectedPacketPolicy.Custom custom -> custom.handle(context);
     * }
     * }
     *
     * @author Erik Pförtner
     * @see UnexpectedPacketPolicy#close()
     * @since 0.1.0
     */
    final class Close implements UnexpectedPacketPolicy {

        /**
         * The one instance, since the case has no state to tell two of them apart by.
         * {@link UnexpectedPacketPolicy#close()} hands it out and nothing else can.
         */
        private static final Close INSTANCE = new Close();

        /**
         * Builds the one instance. Private so that {@link #INSTANCE} stays the only one, which is what
         * lets a caller compare policies by identity.
         */
        private Close() {
        }

        /**
         * Returns the word a rejection log line names this policy by.
         *
         * @return {@code close}
         */
        @Override
        public @NotNull String toString() {
            return "close";
        }
    }

    /**
     * The case that discards the packet and reads on.
     *
     * <p>Has no state, so there is one instance and {@link UnexpectedPacketPolicy#drop()} is the
     * only way to obtain it. It carries no obligation to advance a reader past anything: a dropped
     * packet is a whole frame discarded, and the frame boundary is what keeps the stream in step.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Stateless, and therefore safe to share between connections and threads.
     *
     * {@snippet lang=java :
     * UnexpectedPacketPolicy tolerant = UnexpectedPacketPolicy.drop();
     * }
     *
     * @author Erik Pförtner
     * @see UnexpectedPacketPolicy#drop()
     * @since 0.1.0
     */
    final class Drop implements UnexpectedPacketPolicy {

        /**
         * The one instance, since the case has no state to tell two of them apart by.
         * {@link UnexpectedPacketPolicy#drop()} hands it out and nothing else can.
         */
        private static final Drop INSTANCE = new Drop();

        /**
         * Builds the one instance. Private so that {@link #INSTANCE} stays the only one, which is what
         * lets a caller compare policies by identity.
         */
        private Drop() {
        }

        /**
         * Returns the word a rejection log line names this policy by.
         *
         * @return {@code drop}
         */
        @Override
        public @NotNull String toString() {
            return "drop";
        }
    }

    /**
     * The case that hands the packet's context to a {@link Callback}.
     *
     * <p>The only case that carries anything, which is why the three are a sealed hierarchy rather
     * than an enum: an enum constant is one fixed instance per name, so
     * {@code custom(myCallback)} could not be one.
     *
     * <p>A class rather than a record, and holding the callback privately rather than exposing it
     * as a component, because there is exactly one thing to do with a callback and that is call it.
     * {@link #handle(PacketContext)} is that one thing, which is what lets "an exception from the
     * callback is not swallowed" be a property of a single method instead of a hope about every
     * call site.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Immutable. Whether calling it concurrently is safe is a question about the callback the
     * user supplied, not about this value.
     *
     * {@snippet lang=java :
     * UnexpectedPacketPolicy policy = UnexpectedPacketPolicy.custom(context -> rejections.record(context));
     *
     * if (policy instanceof UnexpectedPacketPolicy.Custom custom) {
     *     custom.handle(new PacketContext(PhaseId.of("login"), PacketDirection.TO_ACCEPTOR, 7));
     * }
     * }
     *
     * @author Erik Pförtner
     * @see UnexpectedPacketPolicy#custom(Callback)
     * @since 0.1.0
     */
    final class Custom implements UnexpectedPacketPolicy {

        /**
         * What to do about a packet no phase expected. Held privately rather than exposed as a
         * component because there is exactly one thing to do with it, and {@link #handle(PacketContext)}
         * is that thing: a callback nobody else can reach is a callback whose exceptions have one path
         * out.
         */
        private final Callback callback;

        /**
         * Binds the case to its callback.
         *
         * <p>Private because {@link UnexpectedPacketPolicy#custom(Callback)} is where the argument is
         * checked, and it is also what keeps the sealed hierarchy closed to instances built elsewhere.
         *
         * @param callback what to do about a packet no phase expected, already known to be
         *                 non-{@code null}
         */
        private Custom(final @NotNull Callback callback) {
            this.callback = callback;
        }

        /**
         * Calls the callback with the packet no phase expected.
         *
         * <p>Nothing is caught here. An exception the callback raises leaves this method as it was
         * thrown, unwrapped and unlogged, because a value that holds a callback is the wrong place
         * to decide what a failing callback means for a connection.
         *
         * @param context the phase the connection was in, the direction the packet traveled and
         *                the id it arrived under
         * @throws NullPointerException if the context is {@code null}
         */
        public void handle(final @NotNull PacketContext context) {
            Objects.requireNonNull(context, "context");
            this.callback.onUnexpectedPacket(context);
        }

        /**
         * Returns the word a rejection log line names this policy by.
         *
         * <p>The callback itself is not rendered: it is usually a lambda, whose {@code toString} is
         * a synthetic class name that tells a reader nothing and changes between compilations.
         *
         * @return {@code custom}
         */
        @Override
        public @NotNull String toString() {
            return "custom";
        }

        /**
         * Returns whether the given object is a {@code Custom} wrapping the same callback.
         *
         * <p>Compared by the held callback's own identity/equality rather than never being equal to
         * anything, so that building the same protocol definition twice - two separate
         * {@code custom(sameCallback)} calls, where {@code sameCallback} is the one instance a phase
         * is configured with - produces policies, and the tables that hold them, that compare equal.
         * A class rather than a record was the decision this type made for a different reason (see
         * the class documentation); the lost value equality was a side effect of that decision, not
         * the point of it.
         *
         * @param other the object to compare against
         * @return {@code true} if {@code other} is a {@code Custom} holding an equal callback
         */
        @Override
        public boolean equals(final @Nullable Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof final Custom that)) {
                return false;
            }
            return this.callback.equals(that.callback);
        }

        /**
         * Returns a hash code consistent with {@link #equals(Object)}.
         *
         * @return the held callback's hash code
         */
        @Override
        public int hashCode() {
            return this.callback.hashCode();
        }
    }
}
