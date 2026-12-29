package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SingleThreadEventLoop;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.SingleThreadEventExecutor;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Stops a connection from reading while a packet of a phase that can lead into encryption is with its
 * listener, and lets it read again once the event loop has run what that packet's listener left for
 * it.
 *
 * <h2>Why</h2>
 *
 * <p>A late encryption handover is bound to a packet: the peer sends it in the clear and everything
 * after it belongs to the protected channel. A listener of an
 * {@link DispatchMode#ORDERED_OFFLOAD ORDERED_OFFLOAD} phase cannot make the handover itself - it
 * runs off the event loop, and the handover belongs on it - so it queues the handover through
 * {@code channel.eventLoop().execute(...)}. Between the moment the packet was handed to the offload
 * thread and the moment that task runs, a connection that kept reading would frame whatever arrived
 * next as packets of the plaintext phase and pass them on, although the peer had already sent the
 * packet that ends that phase. The check made at the handover cannot see them: they came in another
 * read, and the count of frames it relies on describes only the read that carried the switch packet.
 *
 * <p>A listener on the event loop that defers the handover the same way has the same gap. Netty
 * reads a socket several times in one pass of its read loop when a read fills the buffer it was
 * given, and runs the tasks queued meanwhile only after that pass: the deferred handover runs after
 * the reads that followed the one carrying the switch packet, and whatever they framed was passed on
 * as plaintext first.
 *
 * <p>So for such a phase this connection stops reading from the socket when it hands a packet to
 * the offload thread, or once its listener on the event loop has returned having queued a task (see
 * below), and the dispatcher holds
 * back every further frame - those already cut out of the same read included - instead of passing
 * it on. Reading starts again, and the held frames are passed on in order, once no packet of the
 * phase is outstanding and the event loop has run every task the listener queued before it returned
 * - the handover among them, if this packet was the one the switch is bound to. A handover that finds
 * frames held back refuses the connection with {@code AC3006} and discards them undelivered; whatever
 * the peer sent after them is read by whatever handler that handover put ahead of the framing layer,
 * never as plaintext. Frames the peer sent ahead of the switch packet are passed on before it, as
 * always; a handover made from a task after the read still refuses a peer that bundled them with the
 * switch packet, as in 0.1.1, and only one made in the listener of the switch packet accepts them -
 * during the read, or when the switch packet was itself held back and is passed on afterwards.
 *
 * <h2>Which phases</h2>
 *
 * <p>A phase pauses when it is itself {@link SecurityLevel#PLAINTEXT} and has a declared transition
 * into a phase that is {@link SecurityLevel#ENCRYPTED}: exactly the phases a late handover can be
 * made from without the next phase refusing the channel. An offloaded phase pauses when it hands a
 * packet to the offload thread; a phase handled on the event loop pauses once its listener has
 * returned, so the read loop stops after the read in progress. Every other phase reads on while its
 * listener works, as before - with one exception: a packet of another phase whose listener moved the
 * connection into a phase that pauses, pauses it as well once that listener has returned, whether or
 * not it queued a task, because it may have queued the handover in the same call.
 *
 * <p>A listener on the event loop that queued nothing costs no pause. The number of tasks waiting on
 * the event loop is read before the packet is handed to the listener and again after it returned;
 * only if it changed - the listener queued a task, or another thread did meanwhile - does the
 * connection pause and pass further frames on one task later. A packet whose listener queued nothing
 * cannot have deferred a handover through {@code execute}, so the next frame is passed on at once, in
 * the same read. An event loop that does not report its waiting tasks - the one of an
 * {@code EmbeddedChannel} - pauses after every packet. An offloaded phase pauses after every packet,
 * as in 0.1.1, because its listener runs on another thread.
 *
 * <h2>When the handover does not happen</h2>
 *
 * <p>A connection is never left paused by a listener that does not switch. A listener that returns
 * without queuing a handover, or whose phase change is not made, lets reading start again exactly as
 * one that switched does. A listener that throws ends the connection through the dispatcher's own
 * failure path, which turns reading off for good, so nothing is resumed there. A connection that
 * closed meanwhile is not touched. The resume restores reading only if this class was the one that
 * turned it off, so an application that turned reading off itself is not overruled.
 *
 * <p>What counts as queued is a task added with {@code execute}, {@code submit} or
 * {@code lazyExecute}, or with {@code SingleThreadEventLoop.executeAfterEventLoopIteration}, and a
 * listener of a future notified on the event loop before the listener returned: the resume is
 * queued with {@code execute} and, while anything else waits, again as a tail task, so it runs
 * behind all of them. A task added with {@code schedule}, a handover from a callback after the
 * listener returned, from another thread, or from a future listener notified later is not covered:
 * the resume runs first and passes the held frames on as plaintext. Such a handover is judged as
 * in a phase that holds nothing back: it refuses the connection after the fact only when the most
 * recent read that produced a frame produced more than one, and goes ahead if a later read with a
 * single frame arrived before it, even though the packets behind the switch packet were delivered
 * in the clear, as in 0.1.1. Every handover made after the read is judged by that count, covered or
 * not; for a covered one it is the count of the read that carried the switch packet, so a queued
 * one also refuses frames the peer bundled ahead of the switch packet.
 * The documented route queues it from the listener itself, before it returns.
 *
 * <h2>Thread safety</h2>
 *
 * <p>{@link #pause(Channel)} and the resume run on the connection's event loop only;
 * {@link #resumeLater(ChannelHandlerContext, Runnable)} is called from the
 * offload thread or the event loop and does nothing but queue the resume, which on the event loop
 * runs as a task of its own, never inline. The fields are therefore only ever
 * touched by the event loop and need no coordination.
 *
 * @author Erik Pförtner
 * @since 0.1.1
 */
final class ReadPause {

    // Packets of a pausing phase whose listener has not returned, or whose resume has not run yet.
    private int outstanding;

    // Whether reading was on when this connection paused it, and so is this class's to restore.
    private boolean turnedOff;

    /**
     * Answers whether the given phase stops reading until the event loop has run what the listener
     * of one of its packets queued.
     *
     * @param protocol the protocol the phase belongs to
     * @param phase    the phase
     * @param declared the phase's declared attributes
     * @return {@code true} for a plaintext phase with a declared transition into an encrypted phase,
     *         whatever its dispatch mode
     * @throws NullPointerException if any argument is {@code null}
     */
    static boolean pausesReads(final @NotNull Protocol protocol, final @NotNull PhaseId phase,
                               final @NotNull PhaseAttributes declared) {
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(phase, "phase");
        Objects.requireNonNull(declared, "declared");
        if (declared.securityLevel() != SecurityLevel.PLAINTEXT) {
            return false;
        }
        for (final PhaseId next : protocol.phases()) {
            if (protocol.allowsTransition(phase, next)
                    && protocol.securityLevel(next) == SecurityLevel.ENCRYPTED) {
                return true;
            }
        }
        return false;
    }

    /**
     * Answers how many tasks are waiting on the given event loop, or {@code -1} if it does not say.
     * Read on the event loop before a packet of a pausing phase is handed to its listener there.
     *
     * @param executor the connection's event loop
     * @return the number of waiting tasks, or {@code -1} for an executor that does not report them
     * @since 0.1.2
     */
    static int waitingTasks(final @NotNull EventExecutor executor) {
        return executor instanceof final SingleThreadEventExecutor loop ? loop.pendingTasks() : -1;
    }

    /**
     * Answers whether a listener on the event loop may have queued a task there while it had a packet
     * of a pausing phase, which is when the connection must pause before passing the next frame on.
     * Only the event loop itself takes tasks off its queue, and it was busy with the listener, so an
     * unchanged count means nothing was queued.
     *
     * @param executor the connection's event loop
     * @param before   what {@link #waitingTasks(EventExecutor)} answered before the listener ran
     * @return {@code true} unless the event loop reports exactly as many waiting tasks as before
     * @since 0.1.2
     */
    static boolean mayHaveQueued(final @NotNull EventExecutor executor, final int before) {
        return before < 0 || waitingTasks(executor) != before;
    }

    /**
     * Stops the channel from reading, on the event loop, after a packet of a pausing phase has been
     * handed to the offload thread or its listener on the event loop has returned. Until the matching
     * {@link #release()} the dispatcher holds back every further frame.
     *
     * @param channel the connection's channel
     */
    void pause(final @NotNull Channel channel) {
        this.outstanding++;
        if (this.outstanding == 1 && channel.config().isAutoRead()) {
            channel.config().setAutoRead(false);
            this.turnedOff = true;
        }
    }

    /**
     * Answers whether a packet of a pausing phase is still with its listener, or the event loop has
     * not yet run what that listener queued.
     *
     * @return {@code true} while a pause has not been released
     */
    boolean isHolding() {
        return this.outstanding > 0;
    }

    /**
     * Queues the given step on the event loop, from the offload thread or from the event loop itself,
     * once the listener of a packet that paused has returned. Queued after whatever that listener
     * queued itself with {@code execute}, {@code submit}, {@code lazyExecute} or
     * {@code SingleThreadEventLoop.executeAfterEventLoopIteration}, so a handover it queued that way
     * has run by the time the step does; on the event loop it runs as a task of its own, never
     * inline. A task the listener scheduled with {@code schedule} is not waited for.
     *
     * @param ctx  the dispatcher's context
     * @param step what to run on the event loop, which calls {@link #release()} first
     */
    void resumeLater(final @NotNull ChannelHandlerContext ctx, final @NotNull Runnable step) {
        try {
            final EventExecutor loop = ctx.executor();
            if (loop instanceof final SingleThreadEventLoop single) {
                // Queued with execute first, so it runs behind every task queued with execute before
                // it - a handover among them - even when the loop's time budget cuts its task queue
                // short. When it runs and the loop has nothing else waiting, in its task queue or among
                // its tail tasks, everything queued before it has run and the step runs at once: on
                // the loop's own thread the count only grows behind its back, so zero is exact. Else
                // it is queued again as a tail task, so it also runs behind every tail task queued
                // before it, which the loop runs only after its task queue. Either way it runs before
                // the loop reads the socket again, and a listener that queues a task for every packet
                // does not cost a pass of the loop for each one.
                loop.execute(() -> {
                    if (single.pendingTasks() == 0) {
                        step.run();
                    } else {
                        single.executeAfterEventLoopIteration(step);
                    }
                });
            } else {
                loop.execute(step);
            }
        } catch (final RuntimeException theLoopIsGone) {
            // The event loop has stopped, and the channel with it: there is nothing left to resume.
        }
    }

    /**
     * Releases one pause, on the event loop.
     *
     * @return {@code true} once no pause is outstanding any more
     */
    boolean release() {
        this.outstanding--;
        return this.outstanding == 0;
    }

    /**
     * Turns reading on again at once, on the event loop, if this class turned it off, whether or not
     * a pause is still outstanding - for a dispatcher that is leaving the pipeline and will hold
     * nothing back any more. A pause released afterwards finds nothing left to restore.
     *
     * @param channel the connection's channel
     * @param ending  whether the connection is being ended, in which case reading stays off
     */
    void giveUp(final @NotNull Channel channel, final boolean ending) {
        if (!this.turnedOff) {
            return;
        }
        this.turnedOff = false;
        if (!ending && channel.isActive()) {
            channel.config().setAutoRead(true);
        }
    }

    /**
     * Turns reading on again, on the event loop, once no pause is outstanding and nothing is held
     * back - but only if this class turned it off, and not for a connection that is ending.
     *
     * @param channel the connection's channel
     * @param ending  whether the connection is being ended, in which case reading stays off
     */
    void restore(final @NotNull Channel channel, final boolean ending) {
        if (this.outstanding > 0 || !this.turnedOff) {
            return;
        }
        this.turnedOff = false;
        if (!ending && channel.isActive()) {
            channel.config().setAutoRead(true);
        }
    }
}
