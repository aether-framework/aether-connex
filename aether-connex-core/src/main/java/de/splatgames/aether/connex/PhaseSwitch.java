package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.EncryptionGate;
import de.splatgames.aether.connex.core.internal.PacketDispatcher;
import de.splatgames.aether.connex.core.internal.PacketEncoder;
import de.splatgames.aether.connex.core.internal.jfr.PhaseChangedEvent;
import io.netty.channel.ChannelPipeline;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * Moves one connection out of the phase it is in and into the phase that follows it.
 *
 * <p>A connection's phase is held in three places and this is the one thing that writes all three:
 * {@link PacketDispatcher}'s copy, which decides the table the next frame is decoded against,
 * {@link PacketEncoder}'s copy, which decides the table the next packet is encoded against, and the
 * copy {@link Connection#phase()} answers with. A change written into one of them and not the others
 * is a connection that reads one phase and writes another, so there is one caller of all three and
 * this is it.
 *
 * <h2>Bound to a position in the stream, not to a moment in time</h2>
 *
 * <p>Netty's {@code ByteToMessageDecoder} fires each frame it cuts all the way through the pipeline
 * before it decodes the next one out of the same read. So a change asked for from inside a listener's
 * own call - synchronously, on the event loop, before that listener returns - is already written by
 * the time the frame behind it is decoded, even when the peer sent both frames in one socket read.
 * That is the whole of the guarantee, and it is a guarantee about the call stack rather than about
 * the clock: a change that is instead scheduled, on this loop or any other, returns control to that
 * loop first, and whatever frames the decoder produces in the meantime are decoded against the phase
 * that was still in force. Nothing here can widen that, which is why the thread a change may be asked
 * for from is {@link Connection#enterPhase(PhaseId)}'s own contract rather than this class's.
 *
 * <h2>Both directions, and what the encoder does in between</h2>
 *
 * <p>The two ends of a connection do not change phase at the same instant and cannot be made to: one
 * of them sends the packet that ends the phase and the other learns of it a network away. What is
 * bound to the packet is the position, not the time. The sending end encodes that packet in the old
 * phase, hands it to the framing layer, and only then changes; from that moment its encoder is in the
 * new phase, while the bytes it wrote are still crossing the wire and the peer is still in the old
 * one. The peer decodes those bytes against the old phase, because they arrived ahead of anything the
 * new phase could produce, and changes as it handles them. Both ends therefore cut the stream at the
 * same packet even though they cut it at different times, and nothing waits for an acknowledgement -
 * a connection that waited would spend the wait in neither phase.
 *
 * <h2>The order the three copies move in</h2>
 *
 * <p>The dispatcher moves first, then the encoder, then the connection's own copy. Nothing runs
 * between the first two - no listener, no write, no task - so on one event loop the order of those
 * two is unobservable; it is written this way because if the two writes ever stop being adjacent, the
 * inbound copy is the one with a deadline, the peer's next frame possibly already sitting in the
 * decoder's cumulation buffer.
 *
 * <p>The connection's copy moving last is not arbitrary. It is the only one of the three that is
 * published safely and read from threads that hold nothing, so it is the only one whose intermediate
 * state anything could see: writing it last means a thread that reads {@link Connection#phase()}
 * without coordination never learns of a phase the engine has not fully entered, only of one it has
 * not yet left.
 *
 * <p>The change is announced to the platform's flight recorder last of all, as a
 * {@link de.splatgames.aether.connex.core.internal.jfr.PhaseChangedEvent}, and only if a recording
 * is running with that event enabled. Nothing observes it, so its position is chosen for what it
 * says rather than for what it affects: an event in a recording is a change all three copies have
 * already made, never one that was asked for and refused.
 *
 * <h2>What it refuses</h2>
 *
 * <p>Every change is asked of {@link Protocol#allowsTransition(PhaseId, PhaseId)} first, and a
 * transition the definition did not declare is refused with an {@link IllegalArgumentException}
 * before any of the three copies is touched. That one question also settles a phase the definition
 * never declared at all: a transition naming an undeclared phase is refused when the protocol is
 * built, reporting {@code AC1015}, so no such pair can ever be in the matrix to be answered
 * {@code true} here. The refusal carries no diagnostic code of its own - a diagnostic is collected
 * while a protocol is being built, and this is a live connection being asked to do something its
 * definition does not describe.
 *
 * <p>A transition the definition does declare is then asked of
 * {@link EncryptionGate#requireAProtectedChannel(ChannelPipeline, Protocol, PhaseId, String)}, which
 * refuses a phase requiring an encrypted channel while nothing ahead of the frame decoder in this
 * connection's pipeline is protecting it. That one raises a distinct
 * {@link de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException} carrying a code,
 * {@code AC3004}, and the difference is not an inconsistency: the refusal above is about a
 * definition, which a developer reads beside the message, and this one is about a channel, whose
 * state at the moment of the move is nowhere in the source - so the reason a connection closed has
 * to be a token that can be searched for, and a type a caller can catch on its own. Both refuse
 * before any of the three copies is touched, and both leave the connection in the phase it was in.
 *
 * <h2>Thread safety</h2>
 *
 * <p>None of its own: this belongs to one connection and runs on that connection's event loop, which
 * is what lets the two engine copies stay plain fields.
 *
 * @author Erik Pförtner
 * @see Connection#enterPhase(PhaseId)
 * @since 0.1.0
 */
final class PhaseSwitch {

    /**
     * The definition this connection speaks, held because the matrix of which phase may follow which
     * lives on it and nowhere else.
     */
    private final Protocol protocol;

    /**
     * The inbound half, whose phase decides the table the next frame is decoded against.
     */
    private final PacketDispatcher dispatcher;

    /**
     * The outbound half, whose phase decides the table the next packet is encoded against.
     */
    private final PacketEncoder encoder;

    /**
     * The connection whose third copy of the phase is kept in step through
     * {@link ConnexChannel#recordPhase(Connection, PhaseId)}.
     */
    private final Connection connection;

    /**
     * The pipeline of the channel this connection speaks over, held because it is what answers
     * whether the channel is encrypted and nothing else this class holds can.
     */
    private final ChannelPipeline pipeline;

    /**
     * Holds the three writers one connection's phase lives in.
     *
     * <p>The dispatcher and the encoder are checked against each other here, because this is the only
     * place that ever holds both for the same connection: neither's own constructor can make this
     * check on its own, since {@link PacketEncoder} is never handed the {@link Protocol} that would let
     * it confirm its initial phase against {@link Protocol#initialPhase()} the way
     * {@link PacketDispatcher}'s constructor already does for itself.
     *
     * @param protocol   the definition the connection speaks, which is where the transitions are
     * @param dispatcher the inbound half of the engine for this connection
     * @param encoder    the outbound half of the engine for this connection
     * @param connection the connection those two halves were built for
     * @param pipeline   the pipeline of the channel that connection speaks over, which is what says
     *                   whether the channel is encrypted
     * @throws NullPointerException     if any argument is {@code null}
     * @throws IllegalArgumentException if the dispatcher and the encoder do not agree on the phase
     *                                  this connection is in
     */
    PhaseSwitch(final @NotNull Protocol protocol,
                final @NotNull PacketDispatcher dispatcher,
                final @NotNull PacketEncoder encoder,
                final @NotNull Connection connection,
                final @NotNull ChannelPipeline pipeline) {
        this.protocol = Objects.requireNonNull(protocol, "protocol");
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
        this.encoder = Objects.requireNonNull(encoder, "encoder");
        this.connection = Objects.requireNonNull(connection, "connection");
        this.pipeline = Objects.requireNonNull(pipeline, "pipeline");
        if (!dispatcher.phase().equals(encoder.phase())) {
            throw new IllegalArgumentException(
                    "A connection's inbound and outbound halves have to start in the same phase, and "
                            + "this dispatcher was built to start in \"" + dispatcher.phase().name()
                            + "\" while this encoder was built to start in \"" + encoder.phase().name()
                            + "\". Build both from the same protocol.initialPhase().");
        }
    }

    /**
     * Moves this connection into the given phase, or refuses a transition the definition never
     * declared.
     *
     * <p>Called on the connection's own event loop and from nowhere else - two of the three copies
     * are plain fields read once per packet, and a write from another thread would publish a phase
     * that loop may never see. The whole of the change happens before this returns, which is what
     * binds it to the packet whose listener asked for it.
     *
     * <p>The phase is not checked for {@code null} here: this is reached only through
     * {@link Connection#enterPhase(PhaseId)}, which is the boundary the application hands one across
     * and the one place responsible for rejecting it.
     *
     * <p>A connection whose dispatcher {@link PacketDispatcher#refused() has already ended it} is left
     * exactly where it is rather than moved or refused with an exception - the same discard
     * {@link Connection#enterPhase(PhaseId)} already documents for a connection that is closing,
     * detached or already closed. Its next frame, if it is ever handed one, will never reach a
     * listener, so there is no position left in the stream for a change to bind to, and a caller
     * reacting to the very failure that ended the dispatcher - from a handler placed after it in the
     * pipeline, for instance - must not be able to move a connection that is already over.
     *
     * @param target the phase to move into, already checked for {@code null} by the caller
     * @throws IllegalArgumentException if the protocol declares no transition from the phase this
     *                                  connection is in to the given one
     * @throws de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException {@code AC3004}
     *                                  if that phase requires an encrypted channel and nothing ahead
     *                                  of the frame decoder in this connection's pipeline is
     *                                  protecting it
     */
    void enterPhase(final @NotNull PhaseId target) {
        if (this.dispatcher.refused()) {
            return;
        }
        // The dispatcher's copy rather than either of the other two: they are written together and
        // never disagree, and it is the one the next frame will be decoded against, so it is the one
        // a transition has to be legal from.
        final PhaseId current = this.dispatcher.phase();
        if (!this.protocol.allowsTransition(current, target)) {
            throw new IllegalArgumentException("A connection leaves a phase only along a transition its "
                    + "protocol declared, and this one declares none from \"" + current.name() + "\" to \""
                    + target.name() + "\". Declare it with declareTransition(PhaseId.of(\"" + current.name()
                    + "\"), PhaseId.of(\"" + target.name() + "\")) on the registry this protocol is built "
                    + "from - a transition runs one way, so the reverse one does not declare it - or move "
                    + "to a phase that already follows this one.");
        }
        EncryptionGate.requireAProtectedChannel(
                this.pipeline, this.protocol, target, PipelineSlots.FRAME_DECODER);
        this.dispatcher.enterPhase(target, this.pipeline.context(this.dispatcher));
        this.encoder.enterPhase(target);
        ConnexChannel.recordPhase(this.connection, target);
        recordTheChange(current, target);
    }

    /**
     * Tells the dispatcher that the connection is being closed by its own side, so that no packet
     * reaches a listener from now on.
     *
     * <p>Called by the connection's close on its own event loop. The close may take a while - it waits
     * for an answer still on its way - and the frames of the read that carried the packet whose
     * listener closed are still being handed on while it does.
     */
    void stopDelivering() {
        this.dispatcher.stopDelivering();
    }

    /**
     * Tells the dispatcher that a thread other than the event loop asked for a move into a phase
     * that holds frames back. Any thread may call this.
     */
    void aMoveWasAskedFor() {
        this.dispatcher.aMoveWasAskedFor();
    }

    /**
     * Answers whether a listener of this connection, or the callback of a custom policy, is being
     * called right now. Any thread may ask.
     *
     * @return {@code true} while such a call is running
     */
    boolean isAListenerCallInProgress() {
        return this.dispatcher.isAListenerCallInProgress();
    }

    /**
     * Tells the dispatcher, on the event loop, that a move it was told of with
     * {@link #aMoveWasAskedFor()} has been made, declined or discarded.
     *
     * @param bindsAPacket whether the move was made and was asked for during a listener call of this
     *                     connection, so that a handover queued behind it is bound to that call's packet
     */
    void theMoveAskedForWasCarriedOut(final boolean bindsAPacket) {
        this.dispatcher.theMoveAskedForWasCarriedOut(this.pipeline.context(this.dispatcher), bindsAPacket);
    }

    /**
     * Counts off a move the dispatcher was told of with {@link #aMoveWasAskedFor()} that the event
     * loop will never carry out. Any thread may call this.
     */
    void theMoveAskedForIsNotMade() {
        this.dispatcher.theMoveAskedForWasCarriedOut(null, false);
    }

    /**
     * Records the change that has just been made to the platform's flight recorder, or does nothing
     * at all.
     *
     * <p>Called after all three copies have moved, so a recorded event is a change that happened
     * rather than one that was asked for: a transition the definition does not declare and a phase
     * the channel is not protected for both leave this method unreached.
     *
     * <p>The identity written on the event is the channel's rather than the peer's address, because
     * it is the one value {@link PacketDispatcher} can put on
     * {@link de.splatgames.aether.connex.core.internal.jfr.PacketRejectedEvent} as well, and two
     * events that name a connection differently cannot be read together.
     *
     * @param from the phase the connection was in
     * @param to   the phase it is in now
     */
    private void recordTheChange(final @NotNull PhaseId from, final @NotNull PhaseId to) {
        if (!PhaseChangedEvent.isRecording()) {
            return;
        }
        final PhaseChangedEvent event = new PhaseChangedEvent();
        event.connection = this.pipeline.channel().id().asLongText();
        event.fromPhase = from.name();
        event.toPhase = to.name();
        event.commit();
    }
}
