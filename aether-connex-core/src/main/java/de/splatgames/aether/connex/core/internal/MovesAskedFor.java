package de.splatgames.aether.connex.core.internal;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Counts, for one connection, the moves into a phase that holds frames back which a thread other
 * than the event loop has asked for and the event loop has not made yet.
 *
 * <p>The count is the one piece of a connection's dispatch state that another thread writes: the
 * thread that asks raises it before its call returns, and the event loop lowers it when it has made
 * the move, declined it or discarded it. The event loop reads it before it hands a frame to a
 * listener on the event loop. It is kept here, beside the dispatcher and not in it, because
 * everything the dispatcher holds itself is written by its own event loop alone.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every method may be called from any thread.
 *
 * @since 0.1.3
 */
final class MovesAskedFor {

    private final AtomicInteger outstanding = new AtomicInteger();

    /**
     * Records one more move asked for.
     */
    void asked() {
        this.outstanding.incrementAndGet();
    }

    /**
     * Records that one move asked for has been made, declined or discarded.
     */
    void answered() {
        this.outstanding.decrementAndGet();
    }

    /**
     * Whether a move asked for has not been answered yet.
     *
     * @return {@code true} while at least one is outstanding
     */
    boolean isOutstanding() {
        return this.outstanding.get() != 0;
    }
}
