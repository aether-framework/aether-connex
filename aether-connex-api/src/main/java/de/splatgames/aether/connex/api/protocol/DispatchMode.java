package de.splatgames.aether.connex.api.protocol;

/**
 * Where the packets of one phase are declared to be handled: on the connection's own event loop, or
 * on a thread that connection keeps to itself for its whole life.
 *
 * <p>A phase carries one of these among its {@link PhaseAttributes}, and it names what a listener
 * of that phase may assume about the thread {@code handle} on
 * {@link de.splatgames.aether.connex.api.packet.Packet} runs on. Encoding is not named by it, framing
 * is not named by it, and neither is the write path: a packet's {@code write} runs where the write was
 * started whatever this says. The choice belongs to a phase rather than to a packet or a listener,
 * so a phase whose handlers do real work and a phase that answers from memory can each have the one
 * that suits them, and nothing smaller than a phase gets a vote.
 *
 * <h2>What carries one, and what acts on it</h2>
 *
 * <p>{@link PhaseAttributes} carries it, beside the phase's policy and the level it requires, and a
 * phase declares all three through that one value rather than through a parameter each. The mode a
 * phase declared is readable off a built protocol, once, through
 * {@code Protocol.attributes(phase).dispatchMode()}, and a connection resolves its own copy of it
 * where it enters the phase rather than where a packet arrives.
 *
 * <p>Delivery takes that answer. A packet of a phase declaring {@link #ORDERED_OFFLOAD} is handed to
 * the one thread its connection keeps for its whole life; a packet of a phase declaring
 * {@link #EVENT_LOOP} is handled on the loop that read it, before that read returns. What crosses
 * the thread boundary is the decoded packet alone - the frame is read, the packet decoded and the
 * frame released on the event loop either way - so a packet holding an unretained slice of the frame
 * it came out of is a packet an offloaded phase must not be handed.
 *
 * <p>The loop does not wait for an offloaded listener, and that is what the mode buys: the frames
 * behind the packet being handled are decoded and delivered while it is still out. Two consequences
 * belong to whoever declares a phase this way, and both are in {@link #ORDERED_OFFLOAD}'s own
 * documentation: such a listener may not move its connection into another phase where it stands,
 * only ask its event loop for the move, and a peer may not outrun it without limit.
 *
 * <h2>Why the event loop is the default</h2>
 *
 * <p>{@link #EVENT_LOOP} is what a phase gets when its declaration names no mode of its own, and it
 * costs nothing: the packet is handled on the thread that already read it, where it already is. The
 * price is the rule that comes with it - a handler on the event loop must not block, because the
 * thread it occupies is the same thread that reads every other connection assigned to it, and a
 * handler that waits for a database is a handler that has stopped reading them.
 *
 * <p>{@link #ORDERED_OFFLOAD} is what a phase declares to lift that rule for itself, and the price
 * it names is a thread handover per packet. The handover is why the mode is opt-in rather than a
 * default: measured by {@code OffloadCostDriver} in {@code aether-connex-benchmarks} against this
 * project's own executor, a connection whose thread goes idle between packets and is woken for the
 * next one pays a handover in the microseconds, while a connection whose backlog is growing faster
 * than one thread can drain it pays a per-task cost two orders of magnitude smaller. Two regimes,
 * not one figure: the first dwarfs the handling of a packet a listener answers out of memory, the
 * second is of the same order as the work it is added to, and a connection that is merely busy but
 * keeping up - the ordinary case - pays the first one. Re-run the driver for the current numbers;
 * they are not repeated here because a number copied into a second file is a number nobody
 * re-runs.
 *
 * <h2>There is no unordered mode, and there will not be one</h2>
 *
 * <p>The obvious third value - hand every packet to a pool and let the threads race - is absent on
 * purpose. A protocol is a sequence: a packet that says "I am done sending" means something only
 * after the packets it followed, and a login that overtakes the handshake before it is not a faster
 * conversation but a different and wrong one. Ordering per connection is therefore not a quality of
 * service this framework is willing to trade for throughput, and the trade is refused by not
 * publishing the value rather than by documenting that nobody should pick it.
 *
 * <p>{@link #ORDERED_OFFLOAD} is ordered per connection within that mode, and not across
 * connections, which is where the parallelism it does offer comes from: one connection's packets are
 * handled one at a time in arrival order, while every other connection is handled at the same time.
 * A handler that needs more
 * parallelism than that has it inside itself - it may hand work to a pool of its own - and it does
 * so where the consequence is visible, in application code that knows which of its own operations
 * commute.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Enum constants are immutable and safe to share between threads and to hold in a static field.
 *
 * {@snippet lang=java :
 * // What a phase that answers from memory asks for, and what a phase that talks to an account
 * // store asks for. A declaration names the mode among the rest of what the phase declares.
 * DispatchMode handshake = DispatchMode.EVENT_LOOP;
 * DispatchMode login = DispatchMode.ORDERED_OFFLOAD;
 *
 * registry.declarePhase(loginPhase, PhaseAttributes.defaults().withDispatchMode(login));
 *
 * // The question a handler's author actually has, answered by the phase they are writing for:
 * // whether that phase is allowed to wait for anything, and whether its listener may move the
 * // connection on where it stands - an offloaded one asks its event loop for the move instead,
 * // through Connection.requestPhase.
 * boolean mayTakeItsTime = login == DispatchMode.ORDERED_OFFLOAD;      // true
 * boolean mayEnterAnotherPhase = login == DispatchMode.EVENT_LOOP;     // false
 * boolean mustAnswerAtOnce = handshake == DispatchMode.EVENT_LOOP;     // true
 *
 * // There is no third value to reach for, and a name for one resolves to nothing.
 * DispatchMode.valueOf("UNORDERED");   // IllegalArgumentException
 * }
 *
 * @author Erik Pförtner
 * @see PhaseAttributes
 * @see PhaseId
 * @since 0.1.0
 */
public enum DispatchMode {

    /**
     * The packets of this phase are handled on the connection's event loop.
     *
     * <p>What every phase gets when its declaration names no mode of its own, and what costs a
     * packet nothing beyond the call itself: the thread that read the bytes is the thread that
     * handles them. Every listener of such a phase is bound by the rule the event loop imposes - it
     * must not block, sleep, or wait on anything it did not already have - because the thread it
     * runs on is shared with every other connection assigned to it.
     */
    EVENT_LOOP,

    /**
     * The packets of this phase are handled off the event loop, on one thread the connection keeps
     * for its whole life.
     *
     * <p>Opt-in, and a decision rather than a convenience: every packet of the phase pays a thread
     * handover, which is microseconds on a connection that goes quiet between packets. What it buys
     * is a listener that may take its time without stopping any connection but its own.
     *
     * <p>Ordered means ordered per connection, within this mode: while a connection is in phases
     * declaring this mode, its packets are handled one at a time in the order they arrived, because
     * one thread handles all of them. Two different connections are handled at the same time on
     * different threads, and this says nothing about the order they are served in relative to each
     * other.
     *
     * <p>The qualification is load-bearing at a mode change and nowhere else. A packet of a phase
     * declaring {@link #EVENT_LOOP} is handled on the loop that read it, ahead of anything this
     * connection still has queued here - so a connection moved out of this mode while packets of it
     * are queued handles a packet that arrived later before packets that arrived earlier. Nothing
     * waits for the queue at that boundary, because waiting is what this mode exists to avoid, and
     * the move out of it is made by a caller with no position in the incoming stream anyway.
     *
     * <p>What a listener of such a phase may assume: it is not on the event loop, so it may wait; it
     * is never entered twice at once for the same connection, because that connection's packets go
     * to one serial thread; and the packets it is handed arrived in the order it is handed them.
     * What it may not assume: that the connection is still open, because it may end while the
     * listener works - a packet that is still waiting when the connection ends is skipped, unless the
     * phase declared {@link PhaseAttributes#withDeliveryAfterClose(boolean)}, but a call already
     * running finishes, and this holds for a packet the peer sent right before it closed, which the
     * offload thread may not have taken by the time the event loop reads the end; that the packet
     * still points into the frame it
     * was decoded from, because that frame was released on the event loop before this thread was
     * given anything; and that nothing else of this connection is happening, because the loop reads
     * on while it works.
     *
     * <p>What it may not do is move the connection into another phase where it stands.
     * {@code Connection.enterPhase} refuses a call made from this thread with {@code AC4012} rather
     * than obeying it. The loop does not wait for this listener, so which phase the frames behind
     * this packet are decoded against is settled before it returns, and a move made from here would
     * ask for a decision already taken. What it may do is ask for the move:
     * {@code Connection.requestPhase} hands it to the connection's event loop and is the supported
     * way out of this phase. What that gives up is exactly the thing which could not be had - the
     * move falls where the loop reaches it rather than immediately after this packet, so packets
     * arriving in between are read against the phase being left. Where the move has to fall exactly
     * after the packet that caused it, the phase is two phases: this one, which waits and answers,
     * and an inline one whose listener makes the move - and something already on the event loop has
     * to be what moves the connection into that inline one, because while it is in this phase every
     * packet of it comes here.
     *
     * <p>A peer cannot outrun such a listener without limit. Packets handed over and not yet handled
     * are counted per connection against a maximum, and so are the bytes of their frames, against the
     * phase's {@link PhaseAttributes#offloadQueueLimit()}; a packet past either ends that connection
     * with {@code AC4013} rather than being queued - so a connection whose peer writes faster than its
     * listener handles ends with an exception in its pipeline instead of costing the process memory
     * nothing bounds. The count is the connection's own and never the thread's: a connection sharing
     * a thread with one that has fallen far behind is not refused by that connection's arrears and
     * cannot be ended by them. What it does share with a co-tenant is that thread's time, which is
     * the blast radius a listener that blocks has and the one this mode cannot remove.
     *
     * <p>What stays on the event loop for such a phase is its {@link UnexpectedPacketPolicy}: a
     * packet the phase registers nothing under is never decoded, so there is nothing to hand over
     * and a {@code custom} callback runs where the frame was read and must not block.
     */
    ORDERED_OFFLOAD
}
