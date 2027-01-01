package de.splatgames.aether.connex.core.internal;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts, for one connection, the calls of its listeners - and of the callback of a custom policy
 * for unexpected packets - that are running right now, on the event loop or on the offload thread.
 *
 * <p>A thread that asks for a move into a phase that holds frames back reads it once what follows
 * its request is held back: a move asked for while such a call runs comes behind the packet of that
 * call, before anything the peer sent after it reached a listener, and binds a handover queued
 * behind the move to that packet. It is kept here, beside the dispatcher and not in it, because the
 * event loop and the offload thread both write it, and everything the dispatcher holds itself is
 * written by its own event loop alone.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every method may be called from any thread.
 *
 * @since 0.1.3
 */
final class ListenerCalls {

    private final AtomicInteger running = new AtomicInteger();

    /**
     * Records that a call begins, right before it is made.
     */
    void entered() {
        this.running.incrementAndGet();
    }

    /**
     * Records that a call recorded with {@link #entered()} has returned or thrown.
     */
    void left() {
        this.running.decrementAndGet();
    }

    /**
     * Whether a call is running.
     *
     * @return {@code true} while a call recorded with {@link #entered()} has not left
     */
    boolean areRunning() {
        return this.running.get() != 0;
    }
}
