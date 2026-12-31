package de.splatgames.aether.connex.api.connection;

import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;

import java.net.SocketAddress;
import java.util.Objects;

/**
 * One live conversation with a peer, as the application sees it.
 *
 * <p>This is the handle a user is given and the whole of what the framework hands over: send a
 * packet, close, ask which phase the conversation is in, keep something of your own beside it, and
 * be told when it ends. Everything underneath - the channel, its pipeline, the event loop it runs
 * on, the handler that decoded the packet being answered - stays on the framework's side of this
 * interface.
 *
 * <h2>What is deliberately not here</h2>
 *
 * <p>No {@code ChannelHandlerContext} is reachable from this interface, directly or through
 * anything it returns. Using one from the wrong thread is the most common mistake made against
 * Netty, and it is a mistake that cannot be made against a handle that never carries one: a context
 * is bound to a position in a pipeline and to the loop that pipeline runs on, and it silently
 * misbehaves - reordered writes, a partial pipeline traversal, an exception raised on a thread with
 * nothing to catch it - rather than failing when it is used from elsewhere. The whole surface below
 * is written in this framework's own vocabulary and in the JDK's, so there is nothing here to use
 * from the wrong thread.
 *
 * <h2>Ordering</h2>
 *
 * <p>Packets leave in the order {@link #send(Packet)} was called in, and that holds across threads:
 * a send made from outside the connection's event loop is ordered with respect to sends made from
 * inside it, in the order the two calls returned. A caller does not have to synchronize its own
 * sends, and must not try to arrange this ordering by hand - handing every send to one thread of a
 * caller's own would not add to what is promised here.
 *
 * <p>Two calls that genuinely overlap are not ordered by this, because there is no order between
 * them to preserve; a caller that needs one packet to precede another sends the second after the
 * first has returned. What the promise rules out is the failure that would otherwise be almost
 * guaranteed: a packet sent from an application thread reaching the wire ahead of a packet the
 * event loop sent earlier, because the two took different routes into the pipeline.
 *
 * <p>{@link #enterPhase(PhaseId)} is ordered against {@link #send(Packet)} by the same rule and on
 * the same terms: a call to either one, from any thread, is ordered with respect to a call to
 * either one made from inside the connection's own event loop, in the order the two calls returned.
 * That is what lets a packet belonging to the phase being left and the change that follows it stay
 * in that order on the wire however many threads were involved in asking for either.
 *
 * <p>{@link #close()} is ordered by the same rule as well: a packet handed to {@code send} by
 * another thread before a listener on the event loop closes the connection is written before the
 * close, not discarded by it.
 *
 * <p>What this rule does not order is the peer's packets. A call made from outside the event loop
 * is carried out when the loop gets to it, and the loop may read the peer's next packet between two
 * such calls, even two calls made one right after the other by the same thread. A thread that has
 * to send the last packet of a phase and move into the next one with nothing read in between uses
 * {@link #sendAndRequestPhase(Packet, PhaseId)}, which makes both one step.
 *
 * <p>This is an obligation every implementation of this interface carries, for both methods and not
 * only for {@code send}. A user writing a test double against this interface is bound by the same
 * sentence, and a double whose sends can overtake each other, or whose phase changes can overtake a
 * send or each other, is testing against a connection this framework does not ship.
 *
 * <h2>Closing</h2>
 *
 * <p>{@link #close()} may be called any number of times, from any thread. The first call closes the
 * connection; every later call does nothing, is not an error and returns normally. Nothing has to
 * check whether the connection is already closed before closing it, and two threads racing to close
 * the same connection is a supported situation rather than a bug in the caller.
 *
 * <p>Every listener registered with {@link #onClose(CloseListener)} runs exactly once, no matter
 * how many calls to {@code close} there were and no matter which of them closed the connection. A
 * peer disconnecting, a failure on the connection and a local {@code close} are the same event to a
 * listener: it runs once, for whichever of the three happened first.
 *
 * <p>A packet handed to {@code send} before {@code close} was called is written to the connection
 * before it is closed - but an implementation does not wait for that write to leave indefinitely. A
 * peer that stops reading fills the outbound buffer forever if nothing bounds the wait, so every
 * implementation picks a bound of its own, documents what it picked, and closes the connection once
 * that bound elapses whether or not every packet handed to {@code send} actually left. Whether the
 * peer reads whatever did leave is not something any close can promise either way - the bytes have
 * left, and what happens to them afterwards belongs to the network. What an implementation does
 * promise is not to throw them away itself: the connection this framework ships shuts its output
 * down once the last packet has left and reads and discards what the peer still sends until the peer
 * closes or a second bound elapses, because closing a socket with unread bytes of the peer resets
 * the connection, and a reset can make the peer's system drop packets that had already arrived.
 *
 * <p>{@code close} returns once the close has been requested rather than once it has completed. A
 * caller that has to know it has finished registers a listener; there is no second way to find out,
 * on purpose, because every other way of asking involves blocking a thread that has better things
 * to do.
 *
 * <p>A send made after the connection has closed is discarded and does not throw. Closing is
 * asynchronous and can be caused by the peer, so a caller cannot avoid the race by checking first;
 * an exception here would be an exception no correct caller could prevent. This discard rule wins
 * over every other rule below: {@code close(); send(unregisteredPacket);} is a discarded send, not a
 * reported mistake, because a connection that has already closed has no path left to report one on.
 *
 * <p>Once {@code close} has been called, no further packet reaches a listener of a phase on the
 * event loop. In a phase declared
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD}, packets that still
 * wait for the listener when the connection ends - by {@code close}, by a violation or from the
 * peer's side - are skipped, unless the phase declared
 * {@link de.splatgames.aether.connex.api.protocol.PhaseAttributes#withDeliveryAfterClose(boolean)}.
 * A listener call already running is not interrupted.
 *
 * <h2>The phase a connection is in</h2>
 *
 * <p>{@link #phase()} answers with the phase in force when it was called. Called from the
 * connection's own event loop - which is where a packet listener and a close listener both run -
 * the answer is exact and cannot change underneath the caller. Called from any other thread it is a
 * snapshot: the connection may have moved on by the time the value is returned. An implementation
 * publishes the value safely, so an off-loop caller reads a phase this connection really was in
 * rather than whatever a race left behind; it does not, and cannot, keep that answer current.
 *
 * <p>A decision that has to be made against a phase therefore belongs in a listener, which runs
 * while that phase is the one in force, rather than in code that reads {@code phase()} from another
 * thread and then acts on what it read.
 *
 * <p>{@link #enterPhase(PhaseId)} is what moves a connection on, and a phase change is bound to a
 * position in the byte stream rather than to a moment in time: asked for from the listener handling
 * the packet that ends a phase, it takes effect immediately after that packet, on the outgoing side
 * and the incoming side alike, leaving no window in which a packet is read against a table that is
 * no longer the one in force. Only a transition the protocol declared may be taken, and the whole of
 * what that means is on the method itself.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Every method here may be called from any thread. That is the point of this type: it is the
 * one handle that crosses out of the event loop safely, and an implementation is required to make
 * each method mean the same thing whichever thread called it.
 *
 * {@snippet lang=java :
 * // A listener built for one connection, which answers on it and cleans up after it.
 * public final class LoginHandler implements LoginListener {
 *
 *     private static final ConnectionAttributes.Key<String> ACCOUNT =
 *             ConnectionAttributes.Key.of("account", String.class);
 *
 *     private final Connection connection;
 *
 *     public LoginHandler(Connection connection) {
 *         this.connection = connection;
 *         // Registered once, run once, whoever closes the connection and however often.
 *         connection.onClose(closed -> sessions.release(closed.attributes().get(ACCOUNT)));
 *     }
 *
 *     @Override
 *     public void onLoginRequest(LoginRequest packet) {
 *         this.connection.attributes().set(ACCOUNT, packet.username());
 *         // The last packet of the phase is sent first and the move follows it, so the answer is
 *         // written in the phase the peer is still reading and everything after it in the next one.
 *         this.connection.send(new LoginSuccess(packet.username()));
 *         this.connection.enterPhase(PhaseId.of("play"));
 *     }
 * }
 *
 * // From anywhere else: the last packet is written before the connection goes away.
 * void kick(Connection connection, String reason) {
 *     connection.send(new Disconnect(reason));
 *     connection.close();
 * }
 * }
 *
 * @author Erik Pförtner
 * @see ConnectionAttributes
 * @see de.splatgames.aether.connex.api.packet.Packet
 * @since 0.1.0
 */
public interface Connection {

    /**
     * Sends a packet to the peer.
     *
     * <p>The call returns once the packet has been handed over, not once it has been written and
     * not once the peer has read it. What is promised about the order it is written in is in this
     * interface's own documentation, under "Ordering", and holds whichever thread this was called
     * from.
     *
     * <p>The packet is encoded against the phase and direction in force at the point it is
     * written, which is not necessarily the phase {@link #phase()} would have answered with a
     * moment earlier. A packet that the connection's protocol does not register for that phase and
     * direction is a mistake in the calling code rather than anything a peer did, and is reported
     * as an {@link IllegalArgumentException}: a
     * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException} is raised only
     * when a protocol is built, by
     * {@link de.splatgames.aether.connex.api.diagnostic.CollectedProblems#throwIfAny()}, and nothing
     * on this call path builds one. A caller that was already on the connection's event loop sees
     * that exception come back out of this call, synchronously, the way any other exception at this
     * call site would. A caller on any other thread does not, because the write outlives the call
     * that asked for it - there, the same mistake closes the connection instead of throwing, exactly
     * as a packet listener that throws already closes the connection elsewhere in this framework, so
     * it is reported rather than silently swallowed.
     *
     * <p>The same holds for every other {@link RuntimeException} raised while the packet is
     * written - by the packet's own {@code write}, for example a {@link NullPointerException} for a
     * {@code null} component, or by its codec: on the event loop it comes back out of this call, and
     * from any other thread it is reported through the connection and closes it. No packet that
     * failed to be written is dropped while the connection carries on.
     *
     * <p>The connections the framework hands out hold to that past the encoding too: a write that
     * fails on its way to the socket, at once or later, and is not thrown at the caller as above,
     * closes the connection, and so does a send that leaves more bytes waiting for a peer that does
     * not read them than the connection allows, with
     * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics#PENDING_WRITES_ABOVE_LIMIT AC4014}.
     * {@link #isWritable()} tells beforehand whether a peer has fallen behind.
     *
     * <p>A send on a connection that has already closed is discarded and does not throw, for the
     * reason this interface's "Closing" section gives, and that discard rule is checked first: it
     * wins over the paragraph above rather than racing it.
     *
     * @param packet the packet to write to the peer
     * @throws NullPointerException if the packet is {@code null}
     * @throws IllegalArgumentException if the connection's protocol does not register this packet
     *         for the phase and direction in force when it is written, and this call was made from
     *         the connection's own event loop; from any other thread the same mistake closes the
     *         connection instead of throwing here
     */
    void send(@NotNull Packet<?> packet);

    /**
     * Returns whether the peer keeps up with what is sent to it.
     *
     * <p>A packet handed to {@link #send(Packet)} is written as soon as the peer's socket takes it.
     * A peer that reads more slowly than it is written to, or not at all, leaves the bytes of every
     * further packet waiting in this end's memory, and an implementation that bounds what may wait
     * closes the connection once the bound is passed. This answers {@code false} well before that
     * point: an application that sends to many connections - a chat room, a feed, a broadcast -
     * asks this before each send to a connection it does not have to answer, and skips or delays
     * what it would have sent to one that has fallen behind, instead of having it disconnected.
     *
     * {@snippet lang=java :
     * for (Connection member : room) {
     *     if (member.isWritable()) {
     *         member.send(message);
     *     }
     * }
     * }
     *
     * <p>Safe from any thread, and a snapshot when called from anywhere but the connection's event
     * loop. It answers {@code true} again once enough of what was waiting has been written; nothing
     * is called back when that happens, so an application that wants to resume asks again later.
     * The connections the framework hands out also answer {@code false} once they have ended.
     *
     * <p>The default implementation answers {@code true}, which is correct for an implementation
     * that never keeps a written packet waiting. An implementation that does overrides this.
     *
     * @return {@code true} if a packet sent now is not expected to wait behind earlier ones for the
     *         peer to read them
     * @since 0.1.1
     */
    default boolean isWritable() {
        return true;
    }

    /**
     * Returns the phase this connection is in.
     *
     * <p>Exact when called from the connection's own event loop, a snapshot when called from
     * anywhere else, as this interface's "The phase a connection is in" section sets out.
     *
     * @return the phase in force when this was called
     */
    @NotNull PhaseId phase();

    /**
     * Moves this connection into another phase.
     *
     * <p>A phase change is bound to a position in the byte stream rather than to a moment in time,
     * and this is what binds it. Called from a packet listener - which runs on the connection's own
     * event loop, while the packet that ends a phase is being handled - the change takes effect
     * before this call returns, so the next packet in the stream is read against the table the new
     * phase declares even when the peer sent it in the same read as the packet that caused the
     * change. That is why a phase a connection moves on from is left in the listener handling the
     * packet that ends it.
     *
     * <p>The outgoing side moves at the same point in the stream, so a packet belonging to the phase
     * being left is sent before this call and one belonging to the phase being entered after it.
     * Nothing waits for the peer: the change takes effect once the causing packet has been handed to
     * this connection, not once the peer has read it, and the peer moves as it decodes that packet.
     * Both ends therefore cut the stream at the same packet while cutting it at different moments,
     * which is the only arrangement that leaves neither end reading against a table the other has
     * already left.
     *
     * <p>Called from any other thread the change is handed to the connection's event loop and is
     * ordered against {@link #send(Packet)} exactly as two sends are ordered against each other: a
     * packet handed to {@code send} before this call is written in the phase being left and one
     * handed to it afterwards in the phase being entered. What such a call cannot have is a position
     * in the incoming stream - packets that arrive between the call and the loop running it are read
     * against the phase that was still in force, whichever ones those turn out to be. A
     * {@code send} and this call made one after the other from such a thread are two separate steps
     * of the loop, and the peer's answer to the packet can be read between them, in the phase being
     * left; {@link #sendAndRequestPhase(Packet, PhaseId)} makes the two one step. A change that has
     * to fall after a particular packet of the peer is asked for from the listener handling that
     * packet, and from nowhere else.
     *
     * <p>Only a transition the protocol declared may be taken, and a transition is directional: that
     * a definition allows {@code login} to be followed by {@code play} says nothing about the
     * reverse, and a phase does not follow itself unless that too was declared. A transition naming
     * a pair the definition never declared at all is refused for the same reason and reported the
     * same way, and so is one naming a pair the definition does declare but that this connection is
     * no longer in a position to take, which is not always a mistake in the calling code: the same
     * call, byte-for-byte, can be refused a second time because {@link #phase()} has already moved
     * on since the first one ran - through this same call racing itself from two threads, through a
     * listener shared across the phases it names being handed two frames that both ask for the same
     * change, or through anything else that moved this connection between the two calls. Reported
     * the way {@link #send(Packet)} reports a packet the current phase does not register: as an
     * {@link IllegalArgumentException} here when the call was made from the connection's own event
     * loop, and by closing the connection when it was made from any other thread, where the caller
     * has already returned and there is nothing left to throw at.
     *
     * <p>A declared transition is also refused when the phase being entered requires more of the
     * channel than this connection has. A phase declared to require an encrypted channel is not
     * entered while nothing is encrypting one, reported as {@code AC3004} by a
     * {@link de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException} - a subtype
     * of {@link IllegalArgumentException} rather than a sibling of it, so a caller that only ever
     * catches the wider type keeps working unchanged - and refused on both threads exactly as an
     * undeclared transition is. That is a property of this connection at this moment rather than of
     * the definition, which is why a definition that builds says nothing about it: whether the
     * handover has happened is known when a connection is made and not when a protocol is frozen. A
     * listener that means to move into such a phase does it after the handover rather than in the
     * callback that asked for one.
     *
     * <p>A call made from the thread a connection's offloaded packets are handled on is refused
     * whatever phase it names, reported as {@code AC4012} by the same exception. A phase declared
     * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} is handled
     * beside the loop that is still decoding the frames behind it, so which phase those frames are
     * read against is settled before such a listener returns, and moving the connection on from
     * there would ask for a decision already taken. What such a listener calls instead is
     * {@link #requestPhase(PhaseId)}, which asks the event loop for the move and makes no claim
     * about where in the incoming stream it falls. A move asked for from any other thread - a
     * listener of an inline phase, an application's own thread - is unaffected by this refusal, and
     * neither of those calls binds the move to a position in the incoming stream either.
     *
     * <p>The connection's own event loop is usually among the threads that refusal leaves alone,
     * because that is where a listener of an inline phase and an application's own scheduled work
     * both run. It is not always among them: an implementation that has no thread of its own left to
     * hand an offloaded phase's packets to - because none was ever needed, or because one that was
     * needed could not be had - and delivers them on the connection's own event loop instead, as a
     * documented fallback rather than a refusal, refuses this call from there too, for the same
     * reason the paragraph above gives: whichever thread is running such a listener is, for that
     * connection, the thread its offloaded packets are handled on. Which of the two the connection's
     * own event loop is depends on the connection rather than on the caller, and a caller of this
     * method cannot tell which applies to it by inspecting anything this interface exposes - only
     * by whether the call it made was refused.
     *
     * <p>That one refusal is raised even on a connection that has already closed, unlike everything
     * else here. Where the call was made from is a property of the code rather than of the
     * connection, so it is the same mistake whichever state the connection happens to be in, and a
     * defect reported only when a peer's timing suits is a defect nobody fixes.
     *
     * <p>A call on a connection that has already closed is discarded and does not throw, for the
     * reason this interface's "Closing" section gives: closing can be caused by the peer, so no
     * caller can avoid that race by checking first.
     *
     * @param phase the phase to move into, which this connection's protocol must declare as one that
     *              may follow the phase the connection is in
     * @throws NullPointerException     if the phase is {@code null}
     * @throws IllegalArgumentException if this connection's protocol declares no transition from the
     *                                  phase it is in to the given one, when this call was made from
     *                                  the connection's own event loop; from any other thread the
     *                                  same mistake closes the connection instead of throwing here
     * @throws de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException {@code AC3004}
     *                                  if that phase requires an encrypted channel and nothing is
     *                                  protecting this connection's, when this call was made from the
     *                                  connection's own event loop; from any other thread the same
     *                                  refusal closes the connection instead of throwing here. Either
     *                                  way, a refusal leaves this connection exactly where it was:
     *                                  {@link #phase()} answers with the same phase it would have
     *                                  before this call, and a caller that means to try a different
     *                                  transition instead may do so immediately, or {@code AC4012}
     *                                  if this call was made from the thread this connection's
     *                                  offloaded packets are handled on, which is thrown there
     *                                  rather than closing the connection because that thread has
     *                                  not returned yet and is where the mistake is
     */
    void enterPhase(@NotNull PhaseId phase);

    /**
     * Asks this connection's event loop to move it into another phase, for a caller that is not in a
     * position to make the move itself.
     *
     * <p>This is the way out of a phase declared
     * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD}, and it is the
     * only method here such a phase's listener may use to move its connection on:
     * {@link #enterPhase(PhaseId)} refuses that listener with {@code AC4012} because a move made
     * where it stands would claim a position in the incoming stream it cannot have. This method
     * claims no such position, which is the whole difference between the two, and it is why it is a
     * separate method rather than a relaxation of that refusal - a caller that wanted the move bound
     * to the packet it is handling has to be told it cannot have that, not given something weaker
     * under the same name.
     *
     * <p>What it does: the move is handed to this connection's event loop and made there. Packets
     * that arrive between this call and the loop running it are read against the phase being left,
     * whichever ones those turn out to be, and packets of the phase being left that were already
     * handed to a listener may still be being handled when the move happens. A move that the
     * protocol does not declare, or one into a phase this connection's channel is not protected
     * enough to enter, is reported through this connection and closes it, exactly as it is for an
     * {@link #enterPhase(PhaseId)} made from any thread that is not the event loop; there is nowhere
     * to throw it, because this call has already returned by then.
     *
     * <p>Called from the connection's own event loop, this is {@link #enterPhase(PhaseId)}: the loop
     * is where the move belongs and it is already there, so the move is made before this returns and
     * it does have a position in the stream. Called on a connection that has already closed it is
     * discarded and does not throw, for the reason this interface's "Closing" section gives.
     *
     * <p>Ordering after such a call is the thing to read twice before using it. This connection's
     * packets are handled in arrival order within one dispatch mode; a move out of an offloaded
     * phase into an inline one changes the mode, and a packet arriving after the move is handled on
     * the event loop while packets of the offloaded phase may still be queued. Arrival order and
     * handling order are then not the same order. A conversation that cannot take that answers its
     * peer and lets the peer's next packet arrive after it, rather than moving under packets that
     * are already out.
     *
     * <p>That answer and this call are two steps of the event loop when they are made from such a
     * listener, or from any thread that is not the loop: the loop can write the answer, read the
     * peer's next packet in the phase being left, and only then move - and a peer that waited for
     * the answer, as it should, is then refused because its packet was read in the wrong phase.
     * {@link #sendAndRequestPhase(Packet, PhaseId)} sends the answer and makes the move as one step,
     * with nothing read in between, and is what such a conversation calls instead of the two.
     *
     * <p>One case is stricter. When this is called from a thread other than the event loop for a
     * plaintext phase with a declared transition into an encrypted phase, what the peer sent behind
     * the moment of the call is kept from the listeners of the phase being left: packets that still
     * wait for the offload thread are not handed to their listener, and frames the event loop reads
     * are held back. When the move is made they are judged like frames held back behind a handover,
     * and a handover queued on the event loop behind the call refuses them. That holds whichever
     * thread makes the call: the listener of an offloaded phase, on the offload thread it runs on,
     * or any other thread, also one a listener waits for. A packet whose listener was already called
     * when the call was made is not taken back. Only a call made while a listener of the connection
     * is running, whose move is then made, binds a handover queued behind it to that listener's
     * packet. Behind a call made while no listener runs, or behind a move that is declined, a
     * handover is refused with {@code AC3006}: what the peer sent behind the last packet was handled
     * in the clear before the call. The listener that is running may be that of a later packet,
     * whose timing the peer chooses, so a call from a thread the listener of the switch packet does
     * not wait for is no protection: make it from that listener, or while that listener waits for it.
     *
     * <p>The default implementation is {@link #enterPhase(PhaseId)}, which is correct for every
     * implementation that never hands a packet to another thread: there is no thread for the
     * refusal to fire on, so the two methods are the same call. An implementation that does offload
     * overrides this with the move it can actually make.
     *
     * @param phase the phase to move into, which this connection's protocol must declare as one that
     *              may follow the phase the connection is in
     * @throws NullPointerException if the phase is {@code null}
     */
    default void requestPhase(final @NotNull PhaseId phase) {
        enterPhase(phase);
    }

    /**
     * Sends the last packet of a phase and moves this connection into the next one, as one step.
     *
     * <p>The packet is encoded and written in the phase being left, the move is made right after it,
     * and no packet of the peer is read in between. That is what a conversation needs whose peer
     * waits for an answer and sends its next packet in the next phase: called separately from a
     * thread that is not the connection's event loop, {@link #send(Packet)} and
     * {@link #requestPhase(PhaseId)} are two steps of that loop, and the peer's next packet can be
     * read between them, in the phase being left, which refuses it.
     *
     * {@snippet lang=java :
     * // In a listener of a phase declared ORDERED_OFFLOAD, or on any thread of the application:
     * connection.sendAndRequestPhase(new Welcome(), PhaseId.of("open"));
     * }
     *
     * <p>Called from the connection's own event loop, this is {@code send(last)} followed by
     * {@code requestPhase(next)}, and a refusal of either is thrown here as those two methods
     * throw it; the move is not made if the packet could not be written. Called from any other
     * thread, both are handed to the loop as one step, ordered against other calls as
     * {@link #send(Packet)} is, and a refusal of either is reported through the connection and
     * closes it. Like {@link #requestPhase(PhaseId)}, this may be called from a listener of a phase
     * declared {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD}. Called
     * on a connection that has already closed it is discarded and does not throw.
     *
     * <p>The default implementation calls {@code send(last)} and then {@code requestPhase(next)},
     * which is correct for every implementation that carries out both on the calling thread. An
     * implementation that hands them to another thread overrides this with one step.
     *
     * @param last the packet to write in the phase being left
     * @param next the phase to move into once it has been written, which this connection's protocol
     *             must declare as one that may follow the phase the connection is in
     * @throws NullPointerException     if either argument is {@code null}
     * @throws IllegalArgumentException if the packet is not registered for the phase being left or
     *                                  the transition is not declared, when this call was made from
     *                                  the connection's own event loop; from any other thread the
     *                                  same mistake closes the connection instead of throwing here
     * @since 0.1.1
     */
    default void sendAndRequestPhase(final @NotNull Packet<?> last, final @NotNull PhaseId next) {
        Objects.requireNonNull(last, "last");
        Objects.requireNonNull(next, "next");
        send(last);
        requestPhase(next);
    }

    /**
     * Returns the application's own state hanging off this connection.
     *
     * <p>The same instance for the life of the connection, and never shared with another
     * connection, so a key set on one connection is not visible from another. The framework reads
     * nothing out of it.
     *
     * @return this connection's attributes, the same instance on every call
     */
    @NotNull ConnectionAttributes attributes();

    /**
     * Returns the address of the peer this connection is talking to.
     *
     * <p>An address to log a peer by or to rate-limit one against, and nothing more: it is a value,
     * not a channel, so nothing reachable from it opens a connection, reads a byte or writes one.
     *
     * @return the peer's address
     */
    @NotNull SocketAddress remoteAddress();

    /**
     * Closes this connection.
     *
     * <p>Idempotent, safe from any thread, and asynchronous: it returns once the close has been
     * requested. Packets already handed to {@link #send(Packet)} are written first, also those
     * another thread handed over just before a listener on the event loop called this, and the
     * listeners registered with {@link #onClose(CloseListener)} run exactly once. The full sentence
     * is in this interface's "Closing" section.
     */
    void close();

    /**
     * Registers a listener to be run when this connection ends.
     *
     * <p>Any number of listeners may be registered, from any thread, and each of them runs exactly
     * once. Ordering is promised only among listeners that were registered while the connection was
     * still open and that therefore run on the connection's event loop: those run in the order they
     * were registered in, so one registered second can rely on the first having finished before it
     * starts. A listener registered after the connection has already ended is outside that ordering
     * entirely - it runs immediately, before this method returns, on whichever thread called it,
     * rather than being dropped, because otherwise a connection that closed between being handed over
     * and being registered against would notify nobody, which is a race no caller can win. Two
     * threads registering late this way may see their own listeners run in either order relative to
     * each other and relative to every listener that already ran on the event loop; a late listener
     * must not depend on anything but the connection it was handed.
     *
     * <p>There is no way to remove a listener, for a connection is closed once and discarded, so a
     * listener outlives nothing and a registration handle would exist only to be forgotten. That is
     * an argument about lifetime, not about count: this method is for a handler to call once, at
     * setup, from code that already holds the connection for as long as it lives - not from inside a
     * per-packet callback, which would register one new listener for every packet a peer chooses to
     * send and leave nothing here to trim the pile back down.
     *
     * <p>A listener runs on the connection's event loop unless it was registered after the
     * connection had already ended, and it must not block in either case: what it holds up is the
     * loop that every other connection on it is being served by.
     *
     * @param listener what to run when this connection ends
     * @throws NullPointerException if the listener is {@code null}
     */
    void onClose(@NotNull CloseListener listener);

    /**
     * What to run when a connection ends.
     *
     * <p>Implemented by the user, registered with {@link Connection#onClose(CloseListener)} and run
     * exactly once per connection - for a peer that disconnected, a failure on the connection or a
     * local {@link Connection#close()}, whichever of the three happened first. A listener is not
     * told which of them it was: an application that has to tell a clean goodbye from a dropped
     * connection reads that off its own state, because the three are indistinguishable at the point
     * a socket stops answering.
     *
     * <p>The connection is handed back so that one listener can serve many connections. It is
     * closed by the time the listener runs, so {@link Connection#send(Packet)} on it is discarded;
     * {@link Connection#attributes()} and {@link Connection#phase()} still answer, and the phase
     * they answer with is the one the connection was in when it ended, which is usually the only
     * thing left worth logging.
     *
     * {@snippet lang=java :
     * connection.onClose(closed -> metrics.sessionEnded(closed.phase()));
     * }
     *
     * @author Erik Pförtner
     * @see Connection#onClose(CloseListener)
     * @since 0.1.0
     */
    @FunctionalInterface
    interface CloseListener {

        /**
         * Called once, when the connection has ended.
         *
         * @param connection the connection that ended, already closed
         */
        void onClose(@NotNull Connection connection);
    }
}
