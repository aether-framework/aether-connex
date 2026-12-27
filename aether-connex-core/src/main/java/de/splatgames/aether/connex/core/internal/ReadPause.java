package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.function.BooleanSupplier;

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
 * the offload thread. Frames already cut out of the same read are still passed on; they are what
 * the handover's own check counts. Reading starts again once no packet of the phase is outstanding
 * and the event loop has run every task the listener queued before it returned - the handover among
 * them, if this packet was the one the switch is bound to. Whatever the peer sent next is then read
 * by whatever handler that handover put ahead of the framing layer, never as plaintext.
 *
 * <h2>Which phases</h2>
 *
 * <p>A phase pauses when it is itself {@link SecurityLevel#PLAINTEXT} and has a declared transition
 * into a phase that is {@link SecurityLevel#ENCRYPTED}: exactly the phases a late handover can be
 * made from without the next phase refusing the channel. An offloaded phase pauses when it hands a
 * packet to the offload thread; a phase handled on the event loop pauses once its listener has
 * returned, so the read loop stops after the read in progress. Every other phase reads on while its
 * listener works, as before. In a pausing phase a connection therefore reads one
 * packet, or the frames of one read, at a time; such phases carry the few packets before encryption,
 * where that costs nothing worth having.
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
 * <p>A handover queued later than the listener's own return - from yet another thread, after the
 * listener has finished - is not covered: the resume would run first. The documented route queues
 * it from the listener itself.
 *
 * <h2>Thread safety</h2>
 *
 * <p>{@link #pause(Channel)} and the resume run on the connection's event loop only;
 * {@link #resumeLater(ChannelHandlerContext, BooleanSupplier)} is called from the
 * offload thread or the event loop and does nothing but queue the resume, which on the event loop
 * runs as a task of its own, never inline. The fields are therefore only ever
 * touched by the event loop and need no coordination.
 *
 * @author Erik Pförtner
 * @since 0.1.1
 */
final class ReadPause {

    // Packets of a pausing phase handed to the offload thread whose resume has not run yet.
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
     * Stops the channel from reading, on the event loop, after a packet of a pausing phase has been
     * handed to the offload thread or its listener on the event loop has returned.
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
     * Queues the resume on the event loop, from the offload thread or from the event loop itself,
     * once the listener of a packet that paused has returned. Queued after whatever that listener
     * queued itself, so a handover it queued has run by the time the resume does.
     *
     * @param ctx    the dispatcher's context
     * @param ending answers, on the event loop, whether the connection is being ended by a failure,
     *               in which case reading stays off
     */
    void resumeLater(final @NotNull ChannelHandlerContext ctx,
                     final @NotNull BooleanSupplier ending) {
        try {
            ctx.executor().execute(() -> resume(ctx.channel(), ending.getAsBoolean()));
        } catch (final RuntimeException theLoopIsGone) {
            // The event loop has stopped, and the channel with it: there is nothing left to resume.
        }
    }

    private void resume(final @NotNull Channel channel, final boolean ending) {
        this.outstanding--;
        if (this.outstanding > 0 || !this.turnedOff) {
            return;
        }
        this.turnedOff = false;
        if (!ending && channel.isActive()) {
            channel.config().setAutoRead(true);
        }
    }
}
