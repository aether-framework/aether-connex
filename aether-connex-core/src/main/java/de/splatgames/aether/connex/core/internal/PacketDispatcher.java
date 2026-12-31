package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.jfr.PacketRejectedEvent;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.EventExecutor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.List;
import java.util.Objects;

/**
 * Turns one frame into one packet and hands it to the listener that declared itself willing to
 * receive it, or refuses it because the connection's current phase registers nothing under its id.
 *
 * <p>This is the engine's last inbound handler and the whole of what a packet's arrival costs: read
 * the id, index the frozen table for the phase this connection is in and the direction it reads,
 * decode with the codec that came back, and let the packet call its own method on the listener. A
 * frame whose id resolves to nothing takes the phase's
 * {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy} instead, and no policy
 * value delivers it.
 *
 * <h2>What is decided once, not per packet</h2>
 *
 * <p>The direction is a role of the connection rather than a property of a packet, so it is fixed
 * for this handler's life and arrives in the constructor. The listeners arrive there too, one per
 * phase, in the order
 * {@link ProtocolTable#phaseIndex(de.splatgames.aether.connex.api.protocol.PhaseId)} assigns - an
 * array a phase index addresses, never a map from a listener class to an instance, because that map
 * would be the per-packet lookup this whole shape exists to avoid, wearing a different hat.
 *
 * <p>The phase is this handler's own state, written by {@link #enterPhase} and read by nothing
 * outside this class. Entering a phase translates it into the table's index once, reads everything
 * that phase was declared with out of the {@link de.splatgames.aether.connex.api.registry.Protocol}
 * once, and picks that phase's listener out of the array once; the phase, the index, the policy and
 * the listener are then plain fields the per-packet path reads.
 * {@link de.splatgames.aether.connex.api.registry.Protocol#attributes(
 * de.splatgames.aether.connex.api.protocol.PhaseId)}
 * is backed by a real map lookup, which is exactly why it is called on phase entry and never on the
 * path a packet takes - and why it is called once there rather than once per attribute, so that a
 * phase change costs one lookup however many attributes a declaration carries.
 *
 * <p>{@link #dispatchMode()} is resolved at the same time and out of the same lookup, and it is one
 * of the fields the per-packet path reads, because delivery branches on it. The branch is a field
 * read and a comparison against an enum constant, taken once a packet has been decoded, so a phase
 * that names no mode pays nothing for the existence of the other one.
 *
 * <h2>Where a decoded packet is handled</h2>
 *
 * <p>A phase declared
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} has its packets
 * handed to the executor this dispatcher was built with, and every other phase is handled inline, on
 * the event loop that read the frame, before {@code channelRead} returns. One executor serves one
 * connection for its whole life, which is where the ordering comes from: a single-threaded serial
 * executor handles that connection's packets one at a time in the order they were handed over, so
 * two packets that arrived in order are handled in order however long the first one takes.
 *
 * <p>That ordering is per connection <em>within one dispatch mode</em>, and the qualification is
 * not a technicality. A packet of an inline phase is handled on the loop that read it, ahead of
 * whatever this connection still has queued on its offload thread - so if the connection's mode
 * changes while packets are queued, a packet that arrived later can be handled first. The change
 * cannot come from an offloaded listener, which is refused with {@code AC4012}, and it cannot come
 * from a packet of the offloaded phase itself for the same reason. What can still do it is an
 * application's own thread calling
 * {@link de.splatgames.aether.connex.api.connection.Connection#enterPhase} while packets are out,
 * and a codec's {@code decode} doing the same from inside the read. Arrival {@code [0, 1, 2]} with
 * the mode changed after {@code 0} was handed over is then handled {@code [2, 0, 1]}. Nothing here
 * waits for the queue to drain at that boundary, on purpose: waiting is what an offloaded phase
 * exists to avoid, and a phase change made from a thread with no position in the incoming stream
 * already has no defined position in it - which is what
 * {@link de.splatgames.aether.connex.api.connection.Connection#enterPhase} says of such a call.
 *
 * <p>A dispatcher built without an executor - the five-argument constructor - handles every phase
 * inline, whatever that phase declared. That is a fallback rather than a failure and it is reported
 * nowhere: {@link de.splatgames.aether.connex.ConnexChannel} supplies an executor for every
 * connection whose protocol declares an offloaded phase, so the fallback is reachable only by
 * constructing this class directly.
 *
 * <p>Only the delivery moves. The frame is read, the id resolved, the codec run and the frame
 * released on the event loop for an offloaded phase exactly as for an inline one; what crosses the
 * thread boundary is the decoded packet and nothing else. A codec that returns a packet holding an
 * unretained slice of the frame therefore hands the offload thread bytes the event loop has already
 * released - a packet is a value, and one that points back into the frame it was decoded from is not
 * one.
 *
 * <p>A phase's {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy} does not move
 * with the delivery. A {@code Custom} callback, the flight recorder event and the rejection line all
 * run on the event loop for an offloaded phase exactly as for an inline one, because a packet the
 * phase registers nothing under was never decoded and there is nothing to hand over.
 *
 * <h2>The loop does not wait, and what that buys and costs</h2>
 *
 * <p>Nothing here holds a frame back while an offloaded packet is out. The next frame is decoded and
 * delivered on the loop while the previous packet is still with the listener, which is what an
 * offloaded phase is for: a connection whose listener waits is a connection that reads on rather
 * than one that stops.
 *
 * <p>One kind of phase is the exception: a plaintext phase with a declared transition into an
 * encrypted one. There the connection stops reading from the socket when it hands a packet over, or
 * once a listener on the loop has returned having queued a task, and holds back every further frame - those of the same
 * read included - until the event loop has run what the listener queued, a handover made through
 * {@code channel.eventLoop().execute(...)} among it. A handover that finds frames held back refuses
 * them undelivered. {@link ReadPause} has the reason and the rules.
 *
 * <p>Whether the frames behind a packet are held back is decided when its listener has returned, by
 * the phase the connection is in then, never by the phase alone in which the packet arrived. A packet
 * that arrived in a phase without such a transition, and whose listener - or whose codec - moved the
 * connection into a phase that has one, pauses the connection exactly as a packet of that phase whose
 * listener queued a task does, without asking whether a task was queued: the tasks waiting on the
 * event loop are counted only before a packet of such a phase is handed over, and this one arrived
 * in another.
 *
 * <p>That is sound only because the phase cannot change underneath it. Which table decodes the next
 * frame is settled while the previous packet is being handled, so a listener that moved the
 * connection on would be asking for frames already decoded against the phase it is leaving to have
 * been decoded against the phase it is entering. {@link de.splatgames.aether.connex.ConnexChannel}'s
 * own connection refuses such a call with {@code AC4012} rather than obeying it, on the thread that
 * made it, which is what leaves this class free to decode ahead.
 *
 * <p>What bounds the work a peer can pile up is this connection's own count of packets handed over
 * and not yet handled, which has a maximum:
 * {@link OrderedOffloadDispatcher#MAX_PENDING_PACKETS_PER_CONNECTION}, and the count of the bytes of
 * their frames, bounded by the offload queue limit of the phase each packet arrived in
 * ({@link de.splatgames.aether.connex.api.protocol.PhaseAttributes#offloadQueueLimit()}). A packet
 * past either is refused
 * with {@code AC4013} and ends this connection, in the same place and the same way a listener
 * throwing does. So a peer writing faster than a listener handles costs that connection its life
 * rather than costing the process memory nothing bounds.
 *
 * <p>A packet that still waits when the connection has ended is skipped on the offload thread: its
 * listener is not called, unless its phase declared
 * {@link de.splatgames.aether.connex.api.protocol.PhaseAttributes#deliversAfterClose()}. Ended means
 * closed by the application, refused here, or closed underneath.
 *
 * <p>The count is this connection's rather than the offload thread's, and that is the whole point of
 * it. Connections share threads, so a maximum on a thread's queue would be reached by one
 * connection's arrears and then refuse whichever connection happened to hand over next - a peer with
 * a handful of connections and a few kilobytes of writes could end other people's connections. The
 * refusal here falls on the connection that earned it, and a connection sharing its thread with one
 * that has stopped draining is not affected at all.
 *
 * <h2>Whoever takes the frame owns it</h2>
 *
 * <p>The frame is released by this handler on every path it can leave by: delivered, dropped,
 * refused, decoded into an exception, or handed to a listener that threw. That is why this extends
 * {@link ChannelInboundHandlerAdapter} rather than {@code SimpleChannelInboundHandler}, whose
 * automatic release would make the release invisible in the source and therefore unreviewable at
 * the one place it can go wrong.
 *
 * <p>A packet the phase does not register costs the whole frame and nothing else. Nothing inside it
 * is read, no reader index is advanced past anything, and the frame boundary the framing layer
 * established is what keeps the stream in step - which is why a dropped packet cannot desynchronise
 * a connection however many bytes it was carrying.
 *
 * <h2>What ends the connection, and why this class does it itself</h2>
 *
 * <p>Eight things end it: a frame with no packet id in it, a malformed id, an id the phase does not
 * register while its policy is the closing one, a codec refusing the bytes, a listener throwing, a
 * {@code Custom} policy callback throwing, this connection being further behind than
 * {@link OrderedOffloadDispatcher#MAX_PENDING_PACKETS_PER_CONNECTION} allows, and an executor
 * refusing to take an offloaded packet - which is what a pool that has been shut down answers a
 * handover with. Each is reported through
 * {@link ChannelHandlerContext#fireExceptionCaught(Throwable)} as itself, auto-read is turned off
 * and the channel is closed here. The seventh is this framework's own {@code AC4013}, in the
 * peer-misbehaved family, because a peer outrunning a listener is a normal operating condition and
 * a caller has to be able to tell it apart by type from a mistake a developer made. The eighth is
 * Netty's own exception in neither family, and it is reported as itself for the same reason the
 * first six are: a connection whose packets cannot reach the thread that was to handle them is over,
 * and wrapping the refusal would only hide which pool refused it.
 *
 * <p>Where this dispatcher is the last handler of the pipeline, nothing behind it would take what it
 * reports, and Netty's tail would log it as an exception nobody handled, with its stack trace. A
 * {@link ProtocolViolationException} - this class's own or one a handler ahead of it raised - is
 * therefore written as one line by {@link ViolationReporter} instead, naming its code, the remote
 * address and the phase. A handler the application installed behind this one is handed every
 * failure as before, and every failure that is not a violation still travels on to the tail. On an
 * {@link EmbeddedChannel}, whose tail logs nothing and keeps the failure for a test to read, a
 * violation travels on to the tail as well.
 *
 * <p>One failure does not end it. {@code AC4012} - the refusal a listener of an offloaded phase gets
 * when it asks its connection to change phase - is thrown at that listener, and if the listener does
 * not catch it, it is announced into the pipeline here and the connection carries on in the phase it
 * was in. That is what the catalog promises for that code, and a connection closed over a call
 * this framework had already declined to make would make the promise false for every listener that
 * does not wrap its own call in a {@code try}.
 *
 * <p>It happens once. The first of those seven ends the connection, and every later one on the same
 * connection is discarded rather than reported: a peer is not told twice, a handler that answered
 * one exception does not see it repeated for every frame that was already in hand, and an offloaded
 * connection with several packets out cannot turn one bad phase into one exception per packet.
 *
 * <p>A dispatcher that has been taken out of the pipeline ends nothing. An offloaded packet handed
 * over before {@link de.splatgames.aether.connex.ConnexChannel#uninstall} ran is still handled after
 * it, and a listener throwing there must not turn a channel the application has taken back into one
 * this framework closes and stops reading on. The failure is announced into that channel's own
 * pipeline, from its head, so the application hears about its listener; nothing else is touched.
 *
 * <p>Closing is done here because nothing in Netty does it. An exception thrown out of
 * {@code channelRead} is caught by the pipeline and, if no handler answers it, reaches
 * {@code DefaultChannelPipeline.onUnhandledInboundException}, which logs a warning and leaves the
 * connection open and reading - so a listener that threw would be followed by the next packet
 * arriving as though nothing had happened. Closing is also not instantaneous: a handler nearer the
 * head may defer it, so every frame arriving after a refusal is released and discarded rather than
 * dispatched.
 *
 * <h2>Diagnostics</h2>
 *
 * <p>{@code AC4010} - a packet arrived under an id the current phase and direction registers
 * nothing under, and that phase's policy is the closing one. A phase that would rather read on
 * declares {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy#drop()}, and one
 * that wants to be told declares
 * {@link de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy#custom}. {@code AC4013} - a
 * peer has handed this connection more packets of an offloaded phase than its listener has handled,
 * past {@link OrderedOffloadDispatcher#MAX_PENDING_PACKETS_PER_CONNECTION}, or more bytes of them
 * than the phase's offload queue limit; the connection is ended
 * rather than queueing another one, and a phase whose listener cannot keep up with what its peers
 * send either does less in the listener or hands its own work to a pool it owns. {@code AC4011} - a
 * codec decoded a packet without reading every byte its frame carried, so bytes after the packet's
 * body were left uninterpreted; the frame is refused rather than accepted with trailing bytes
 * nobody asked about, because otherwise every id would have as many valid encodings as there are
 * ways to pad the frame behind it. Codes raised further down are passed through unchanged:
 * {@code AC2004} for a frame too short to hold an id, {@code AC2000} and {@code AC2001} for an id
 * that is not a well-formed variable-length integer, and whatever a codec reports for a body it
 * will not accept.
 *
 * <p>The {@code AC4010} path also commits a
 * {@link de.splatgames.aether.connex.core.internal.jfr.PacketRejectedEvent} to the platform's
 * flight recorder, and commits it for the dropping and the custom policy too, where no code is
 * reported and no exception is raised - which is the only record a connection quietly discarding
 * traffic leaves anywhere. An event is not a diagnostic and carries no code: a code is a thing a
 * developer is told to act on, and this is a thing an operator queries afterwards.
 *
 * <p>The same path writes one line through {@link RejectionReporter}, which names the id, the phase,
 * the direction, the policy and every phase the protocol does register that id in - the answer to
 * "why did my packet not arrive" without a flight recording. It is off unless an operator enables
 * that logger at {@code TRACE}, and it is bounded twice: one connection is worth
 * {@link RejectionReporter#REPORTS_PER_CONNECTION} lines however many packets it refuses, and every
 * connection together is worth {@link RejectionReporter#LINES_PER_SECOND} lines a second, because
 * the first bound resets with every reconnect and the second is what a reconnecting peer cannot
 * reset.
 *
 * <h2>Performance</h2>
 *
 * <p>The per-packet path consults no map, allocates nothing but the packet itself and the view the
 * id is read through, and does one array read per lookup. The view is sixteen bytes when C2 cannot
 * inline the read into this method and nothing when it can, which is not this class's to choose;
 * {@code PacketDispatchCostTest} in this module measures what a packet actually costs and would
 * fail if this class's dispatch stopped doing the work.
 *
 * <p>An offloaded packet costs the reading thread two objects more: the task the executor is handed,
 * which by construction crosses a thread boundary and so cannot be scalar-replaced away, and the
 * node the executor's queue puts it in. Nothing else is added - the backlog this connection counts
 * on is one object for the connection's whole life, allocated in the constructor, and taking a place
 * on it is an increment - and both are bounded by
 * {@link OrderedOffloadDispatcher#MAX_PENDING_PACKETS_PER_CONNECTION};
 * {@code PacketOffloadCostTest} in this module measures the pair, and is where that figure is
 * recorded: an allocation this framework spends on purpose is held by the test that measures it
 * rather than by a document that can drift from it.
 *
 * <h2>Thread safety</h2>
 *
 * <p>One instance per connection, and never shared. The phase, the resolved policy, the resolved
 * dispatch mode, the resolved listener and the flag that says the connection has been refused are
 * written only by this class's own code on that connection's event loop, so none of them is
 * {@code volatile} and none of them may become so - the frozen table behind them is published once
 * and read without coordination, and a fence here would say something is still being written to
 * it.
 *
 * <p>Offloading leaves that untouched for everything a lookup reads. The work handed to the executor
 * reads none of those fields: it carries the packet and the listener it was resolved against, and
 * the one path that comes back - a listener throwing - comes back as a task on the event loop rather
 * than as a write from the offload thread.
 *
 * <p>One piece of state is written by both threads, and it is named here rather than left to be
 * found: the {@link OrderedOffloadDispatcher.Backlog} this connection counts its arrears on, raised
 * on the loop before a handover and lowered on the offload thread when the listener returns. It is
 * not read by a lookup, it holds nothing a packet is dispatched against, and it is a separate object
 * precisely so that the coordination it needs is where it is needed rather than on the fields this
 * class's per-packet path reads without any.
 *
 * {@snippet lang=java :
 * // One table per protocol, shared by every connection; one dispatcher per connection.
 * Protocol protocol = registry.build();
 * ProtocolTable table = ProtocolTables.of(protocol);
 *
 * // One listener per declared phase, in the order the table indexes them.
 * PacketListener[] listeners = new PacketListener[table.phaseCount()];
 * listeners[table.phaseIndex(PhaseId.of("login"))] = new LoginHandler();
 * listeners[table.phaseIndex(PhaseId.of("play"))] = new PlayHandler();
 *
 * // One thread out of the pool, kept by this connection for its whole life, so that the phases it
 * // declared offloaded are handled in the order their packets arrived.
 * EventExecutor forThisConnection = offload.forConnection();
 *
 * PacketDispatcher dispatcher = new PacketDispatcher(
 *         table, protocol, PacketDirection.TO_ACCEPTOR, listeners, protocol.initialPhase(),
 *         forThisConnection);
 *
 * // Later, on the connection's own event loop and from nowhere else.
 * dispatcher.enterPhase(PhaseId.of("play"));
 * }
 *
 * @author Erik Pförtner
 * @see ProtocolTable
 * @see de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy
 * @since 0.1.0
 */
public final class PacketDispatcher extends ChannelInboundHandlerAdapter {

    /**
     * What a frame held back counts against the phase's offload queue limit at the least, in bytes:
     * one, so that an empty frame counts as well; see {@link #heldCost(ByteBuf)}.
     */
    private static final int LEAST_HELD_FRAME_COST = 1;

    /**
     * The frozen table every lookup reads, shared by every connection speaking this protocol.
     */
    private final ProtocolTable table;

    /**
     * The definition the table was frozen from, held for one reason: it is where everything a phase
     * was declared with lives, and {@link #enterPhase} is the only place that asks for it.
     */
    private final Protocol protocol;

    /**
     * The direction this connection reads, fixed for its life because a direction is a role of the
     * connection rather than something a packet carries.
     */
    private final PacketDirection direction;

    /**
     * One listener per declared phase, indexed by the position
     * {@link ProtocolTable#phaseIndex(PhaseId)} assigns. Cloned at construction so that a caller
     * holding the array it passed in cannot swap a listener under a live connection.
     */
    private final PacketListener[] listeners;

    /**
     * The one thread this connection's offloaded packets are handled on, or {@code null} for a
     * dispatcher that handles every phase inline.
     *
     * <p>Typed as Netty's {@link EventExecutor} rather than as the executor interface of the
     * platform, and that is load-bearing rather than a preference: this class is on the lookup path
     * the architecture tests hold to needing no coordination at all, and a field typed as the
     * platform's interface would put this class's own bytecode into the package that rule bans, for
     * a call the two interfaces spell identically.
     *
     * <p>Final and set once, so it needs no publication of its own beyond the one the constructor
     * already gives every other field here.
     */
    private final @Nullable EventExecutor offload;

    /**
     * How many packets this connection has handed to {@link #offload} and not yet had handled, or
     * {@code null} for a dispatcher that handles every phase inline and can therefore never have
     * one outstanding.
     *
     * <p>One object, allocated once here and never again: the per-packet path raises the count
     * before a handover and lowers it when the listener returns, and neither costs an allocation.
     * It is what bounds this connection's arrears, and it is this connection's own, so a peer that
     * outruns its listener ends its own connection and no other - which is why the count is here
     * rather than on the thread the connection shares with others.
     */
    private final OrderedOffloadDispatcher.@Nullable Backlog backlog;

    /**
     * The phase this connection is in. Written only by {@link #enterPhase}, on this connection's own
     * event loop, and read per packet only to name the phase in a refusal or a policy callback.
     */
    private PhaseId phase;

    /**
     * {@link #phase} as the table addresses it, resolved once on entry so that the per-packet path
     * starts from an {@code int} rather than from a name that has to be scanned for.
     */
    private int phaseIndex;

    /**
     * What {@link #phase} does about a packet it does not register, resolved on entry because the
     * only place a policy lives is a map on the protocol.
     */
    private UnexpectedPacketPolicy policy;

    /**
     * Where packets decoded in {@link #phase} are handled, resolved on entry out of what that phase
     * was declared with.
     *
     * <p>Read on entry rather than per packet for the same reason {@link #policy} is: the only place
     * a mode lives is a map on the protocol. Delivery branches on this field once a packet has been
     * decoded, so on a dispatcher holding an executor it is both what the phase declared and where
     * that phase's packets actually go.
     */
    private DispatchMode dispatchMode;

    /**
     * How many bytes of frames this connection may have waiting for an offloaded listener when a
     * packet of {@link #phase} is handed over, resolved on entry out of what that phase was declared
     * with, for the same reason as {@link #policy}.
     */
    private int offloadQueueLimit;

    /**
     * Whether packets of {@link #phase} that wait for an offloaded listener are still delivered once
     * this connection has ended, resolved on entry like {@link #offloadQueueLimit}.
     */
    private boolean deliversAfterClose;

    /**
     * The listener packets decoded in {@link #phase} are handed to, picked out of {@link #listeners}
     * on entry so that dispatch reads a field rather than an array.
     */
    private PacketListener listener;

    /**
     * Whether {@link #phase} stops this connection from reading until the event loop has run what the
     * listener of one of its packets queued, resolved on entry through {@link ReadPause#pausesReads}.
     */
    private boolean pausesReads;

    /**
     * The plaintext phase without a declared transition into an encrypted phase out of which this
     * connection entered a phase that {@link #pausesReads}, for as long as it stays in phases that do
     * and the hold behind a packet has not been decided since; {@code null} otherwise.
     *
     * <p>Written by {@link #enterPhase} and cleared by {@link #dispatch} where it decides whether the
     * frames behind a packet are held back. A listener, or a codec, that moves the connection does so
     * inside a dispatch, which clears this field right afterwards, so it stays set only when the phase
     * was entered outside the dispatch of a packet - by a task - and no packet has been dispatched in
     * it since. A handover made then is bound to a packet that was handled in the phase named here,
     * behind which nothing was held back, although the phase it is made out of holds frames back;
     * {@link CumulationCheck} reports it once. Touched on the event loop only.
     */
    private @Nullable PhaseId unheldPhaseEnteredFrom;

    // Whether a handover passed the check for plaintext waiting behind it, so that what the framing
    // layer reads from then on comes through the TLS handler that handover put ahead of it.
    private boolean readsThroughTls;

    // Whether a handler reading TLS records was ahead of the frame decoder at the install. Not enough
    // by itself to say that this connection reads through TLS: an OptionalSslHandler leaves the
    // pipeline again for a peer that starts none, so the frame decoder is asked as well what stood
    // ahead of it when the first bytes reached it. While neither this and the decoder's answer nor
    // readsThroughTls holds, a TLS handler ahead of the framing layer was put there by the
    // application, and what this connection holds arrived in the clear before it.
    private boolean tlsHandlerAheadAtInstall;

    // The slot the frame decoder sits in, learnt from rememberTheTlsHandlersOfTheInstall; null for a
    // dispatcher used without the install, which then refuses nothing at removal.
    private @Nullable String frameDecoderSlot;

    /**
     * Turns reading off and on again around the packets of a phase that {@link #pausesReads}; one
     * object per connection, touched on the event loop only.
     */
    private final ReadPause readPause = new ReadPause();

    /**
     * Frames that arrived while a packet of a phase that {@link #pausesReads} was with its listener,
     * or before the event loop had run what that listener queued, in arrival order. They are passed
     * on once the pause is released, or discarded undelivered when a handover finds them here; see
     * {@link ReadPause}. Touched on the event loop only. Normally bounded by what one socket read can
     * carry, because reading is off while anything is held back; a handler of the application's that
     * turns reading on again, or calls {@code read()}, can make it grow, and so can a move another
     * thread asked for, behind which frames are held without reading being paused. So its bytes are
     * also counted against the phase's offload queue limit - plus one frame, as for an offloaded phase
     * - and a connection that would go past it is refused with {@code AC4013}. The packets in
     * {@link #reclaimed} are counted in the same sum. An empty frame counts
     * as {@link #LEAST_HELD_FRAME_COST} byte, so that every frame held brings the connection nearer
     * the limit; see {@link #heldCost(ByteBuf)}.
     */
    private final ArrayDeque<ByteBuf> held = new ArrayDeque<>();

    // What the frames in held count against the phase's offload queue limit: the sum of their
    // heldCost, which is their readable bytes except for an empty frame.
    private long heldBytes;

    /**
     * Whether a frame that was held back is being dispatched at this moment, on the event loop:
     * {@link #afterListener} sets it around its own synchronous call of {@link #dispatch} and nowhere
     * else. While it is set, the listener of that frame is on the call stack - or its codec is - and
     * every frame that arrived behind it is still in {@link #held}, so a handover made now stands
     * where one made during the read stands. A task runs only after that call has returned and never
     * sees it set, and neither does a listener on the offload thread, whose packet is merely handed
     * over inside the call.
     */
    private boolean deliveringAHeldFrame;

    /**
     * Packets taken back from the offload thread's queue because the connection entered a phase that
     * holds frames back while they still waited there, oldest first. They were sent behind the packet
     * whose listener asked for that phase, exactly as the frames in {@link #held} were, and are judged
     * with them: a handover that finds one refuses the connection and discards them, and otherwise
     * they go back to the offload thread, ahead of the held frames, once the pause is over. Each is a
     * place of its own that has not been parked yet.
     */
    private final ArrayDeque<OffloadedPacket> reclaimed = new ArrayDeque<>();

    // The frame bytes of the packets in reclaimed. Counted with heldBytes, in one sum, against the
    // offload queue limit when a further frame would be held back: the packets taken back wait as
    // much as the frames held, and the limit is one for everything that waits.
    private long reclaimedBytes;

    /**
     * Whether something terminal has already ended this connection.
     *
     * <p>Read and written on one event loop and never shared, so it is a plain field. It exists
     * because closing a channel is not instantaneous and a handler nearer the head may make it slow:
     * every frame that arrives while the close is in flight must find a dispatcher that releases it
     * and interprets nothing, rather than one still decoding packets for a connection that is over.
     */
    private boolean refused;

    /**
     * Whether the connection has been closed by its own side, through
     * {@link de.splatgames.aether.connex.api.connection.Connection#close()}.
     *
     * <p>Read and written on one event loop and never shared, so it is a plain field. Kept apart from
     * {@link #refused} because nothing has gone wrong: the application decided to close, and from then
     * on no frame is decoded and no packet reaches a listener, while the close itself may still be
     * waiting for an answer to leave.
     */
    private boolean stopped;

    /**
     * Whether a frame has been dispatched on this connection, to a listener or to the policy for
     * unexpected packets. Until then a handover has no packet it could have come too late for.
     */
    private boolean dispatchedAFrame;

    /**
     * Whether a task this dispatcher queued behind what waited on the event loop before a listener
     * call has not run yet, see {@link #fenceOffWhatWaitsOnTheLoop(ChannelHandlerContext)}.
     */
    private boolean fencePending;

    /**
     * Whether the protocol declares a plaintext phase with a transition into an encrypted phase, so
     * that a handover can be queued behind a packet at all. Without one, nothing is fenced off.
     */
    private final boolean aPhaseHoldsBack;

    /**
     * The moves into a phase that holds frames back that other threads have asked for and the event
     * loop has not made yet. Written by any thread, read by the event loop before it passes a frame
     * on. See {@link #aMoveWasAskedFor()}.
     */
    private final MovesAskedFor movesAsked = new MovesAskedFor();

    /**
     * How many calls of a listener of this connection, or of the callback of a custom policy for
     * unexpected packets, are running right now, on the event loop or on the offload thread.
     * Written by those two threads around each call and read by any thread that asks for a move;
     * see {@link #isAListenerCallInProgress()}.
     */
    private final ListenerCalls listenerCalls = new ListenerCalls();

    /**
     * How many of the pauses {@link #readPause} counts were opened by something that binds no
     * handover to a packet: a move that no listener call asked for or that was declined, and a move
     * out of an offloaded phase while nothing of the connection was with the offload thread. They
     * hold frames back like any other pause, but {@link #isInsideTheWindowOfAPacket()} does not count
     * them. Touched on the event loop only.
     */
    private int unboundPauses;

    /**
     * How many more unexpected packets this connection will write a log line about.
     *
     * <p>Read and written on one event loop and never shared, so it is a plain field. It exists
     * because the rejection path is the peer's to drive: a phase whose policy is the dropping one
     * never closes the connection, so a line per refusal would let a peer that sends ids nothing
     * registers write to an operator's disk as fast as it can write to the socket.
     * {@link RejectionReporter#REPORTS_PER_CONNECTION} is the whole allowance one connection has,
     * and only a line actually handed to the facade spends any of it. This field is one dispatcher's
     * own count, and a dispatcher is built once per connection, so it does not by itself bound a peer
     * that reconnects - {@link RejectionReporter#acquireProcessWideBudget()} is the second bound this
     * class asks, held once for the whole JVM, for exactly that reason.
     */
    private int rejectionReportsLeft = RejectionReporter.REPORTS_PER_CONNECTION;

    /**
     * Creates a dispatcher that handles every phase on the connection's event loop, whatever that
     * phase declared.
     *
     * <p>The same dispatcher {@link #PacketDispatcher(ProtocolTable, Protocol, PacketDirection,
     * PacketListener[], PhaseId, EventExecutor)} builds with no executor to hand a phase's packets
     * to. A phase declaring
     * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} is therefore
     * handled inline here, which is a documented fallback rather than a refusal: the mode a phase
     * declared is still what {@link #dispatchMode()} answers, and nothing about it is reported as a
     * mistake. {@link de.splatgames.aether.connex.ConnexChannel#install} supplies an executor for
     * every connection whose protocol declares an offloaded phase, so this constructor is the shape
     * for a caller that has no pool to offload to and wants none.
     *
     * @param table        the frozen table for this protocol, shared by every connection
     * @param protocol     the definition that table was frozen from, which is where everything the
     *                     phases were declared with lives
     * @param direction    the direction this connection reads, fixed for its life
     * @param listeners    one listener per declared phase, in the order
     *                     {@link ProtocolTable#phaseIndex(PhaseId)} assigns; copied, never held
     * @param initialPhase the phase this connection starts in, which has to be the phase the
     *                     protocol itself starts a connection in
     * @throws NullPointerException     if any argument, or any element of the listener array, is
     *                                  {@code null}
     * @throws IllegalArgumentException under every condition the six-argument constructor names
     */
    public PacketDispatcher(final @NotNull ProtocolTable table,
                            final @NotNull Protocol protocol,
                            final @NotNull PacketDirection direction,
                            final @NotNull PacketListener[] listeners,
                            final @NotNull PhaseId initialPhase) {
        this(table, protocol, direction, listeners, initialPhase, null);
    }

    /**
     * Creates the dispatcher one connection reads through, and names the thread its offloaded phases
     * are handled on.
     *
     * <p>Everything a packet's arrival needs is supplied here, because everything a packet's arrival
     * needs has to be resolvable without a lookup. The table and the protocol are checked against
     * each other: a table frozen from some other definition would index rows this protocol never
     * declared, and the mistake would surface as a packet dispatched to the wrong listener rather
     * than as anything a reader could trace back to this call. The initial phase is checked against
     * the protocol too, and not only against the table: a phase the table holds but the protocol
     * does not start a connection in is a dispatcher built to disagree with its own protocol about
     * where a connection begins, which is the same kind of mistake as the other two and would
     * otherwise surface only as whichever caller wired this dispatcher up choosing the wrong phase
     * for it, silently.
     *
     * @param table        the frozen table for this protocol, shared by every connection
     * @param protocol     the definition that table was frozen from, which is where everything the
     *                     phases were declared with lives
     * @param direction    the direction this connection reads, fixed for its life
     * @param listeners    one listener per declared phase, in the order
     *                     {@link ProtocolTable#phaseIndex(PhaseId)} assigns; copied, never held
     * @param initialPhase the phase this connection starts in, which has to be the phase the
     *                     protocol itself starts a connection in
     * @param offload      the one thread this connection's offloaded packets are handled on, held
     *                     for this dispatcher's life so that they are handled in the order they
     *                     arrived, or {@code null} to handle every phase inline whatever it declared
     * @throws NullPointerException     if any argument other than the executor, or any element of
     *                                  the listener array, is {@code null}
     * @throws IllegalArgumentException if the table and the protocol do not declare the same phases
     *                                  in the same order, if the initial phase is not the one
     *                                  {@link Protocol#initialPhase()} names, if there is not
     *                                  exactly one listener per declared phase, if the initial
     *                                  phase is not one the table holds, or if a phase's listener
     *                                  does not implement the listener interface every id that
     *                                  phase registers in this direction was declared against
     */
    public PacketDispatcher(final @NotNull ProtocolTable table,
                            final @NotNull Protocol protocol,
                            final @NotNull PacketDirection direction,
                            final @NotNull PacketListener[] listeners,
                            final @NotNull PhaseId initialPhase,
                            final @Nullable EventExecutor offload) {
        this(table, protocol, direction, listeners, initialPhase, offload,
                offload == null ? null : new OrderedOffloadDispatcher.Backlog());
    }

    /**
     * Creates the dispatcher one connection reads through, names the thread its offloaded phases are
     * handled on, and takes the backlog that counts what waits for that thread from the caller.
     *
     * <p>For a caller that has to reach the backlog from another thread: the connection a channel
     * install hands out {@linkplain OrderedOffloadDispatcher.Backlog#end() ends} it when the
     * application closes, from whichever thread that happens on, so that packets already waiting are
     * skipped at once rather than after the close has reached the event loop.
     *
     * @param table        the frozen table for this protocol, shared by every connection
     * @param protocol     the definition that table was frozen from
     * @param direction    the direction this connection reads, fixed for its life
     * @param listeners    one listener per declared phase; copied, never held
     * @param initialPhase the phase this connection starts in
     * @param offload      the one thread this connection's offloaded packets are handled on, or
     *                     {@code null} to handle every phase inline whatever it declared
     * @param backlog      this connection's own backlog, which has to be given exactly when an
     *                     executor is, and is {@code null} otherwise
     * @throws NullPointerException     as for the constructor without a backlog
     * @throws IllegalArgumentException as for the constructor without a backlog, and if a backlog is
     *                                  given without an executor or an executor without a backlog
     * @since 0.1.1
     */
    public PacketDispatcher(final @NotNull ProtocolTable table,
                            final @NotNull Protocol protocol,
                            final @NotNull PacketDirection direction,
                            final @NotNull PacketListener[] listeners,
                            final @NotNull PhaseId initialPhase,
                            final @Nullable EventExecutor offload,
                            final OrderedOffloadDispatcher.@Nullable Backlog backlog) {
        if ((offload == null) != (backlog == null)) {
            throw new IllegalArgumentException("A dispatcher is given a backlog exactly when it is given "
                    + "an executor to offload to, and here only one of the two was given.");
        }
        Objects.requireNonNull(table, "table");
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(direction, "direction");
        Objects.requireNonNull(listeners, "listeners");
        Objects.requireNonNull(initialPhase, "initialPhase");
        requireTableOf(table, protocol);
        if (!initialPhase.equals(protocol.initialPhase())) {
            throw new IllegalArgumentException(
                    "The protocol starts a connection in phase \"" + protocol.initialPhase().name()
                            + "\" and this dispatcher was built to start in \"" + initialPhase.name()
                            + "\", so it disagrees with the protocol it was handed about where a "
                            + "connection begins.");
        }
        if (listeners.length != table.phaseCount()) {
            throw new IllegalArgumentException(
                    "A dispatcher is handed one listener per declared phase, so a table over "
                            + table.phaseCount() + " phases takes " + table.phaseCount()
                            + " listeners, not " + listeners.length + ".");
        }
        this.listeners = listeners.clone();
        for (int index = 0; index < this.listeners.length; index++) {
            Objects.requireNonNull(this.listeners[index],
                    "listeners[" + index + "] for phase " + table.phase(index).name());
        }
        requireListenersMatchEveryRegistration(table, this.listeners, direction);
        this.table = table;
        this.protocol = protocol;
        this.direction = direction;
        this.offload = offload;
        this.backlog = backlog;
        boolean aPhaseHoldsBack = false;
        for (final PhaseId declared : protocol.phases()) {
            aPhaseHoldsBack |= ReadPause.pausesReads(protocol, declared, protocol.attributes(declared));
        }
        this.aPhaseHoldsBack = aPhaseHoldsBack;
        enterPhase(initialPhase);
    }

    /**
     * Refuses a listener array in which some phase's listener does not implement every listener
     * interface an id registered in that phase and this direction was declared against.
     *
     * <p>{@link ProtocolTable#listener(int, PacketDirection, int)} answers which interface an id
     * dispatches to, one id at a time; nothing before this method ever asked it. A phase legally
     * registers two ids against two different listener interfaces, and the one listener instance a
     * phase is handed has to implement all of them, or dispatch would reach an id whose registered
     * interface the supplied instance does not have - a {@link ClassCastException} raised from the
     * synthetic bridge method {@link #deliver} generates, on a peer's first packet under that id,
     * rather than a mistake caught while the dispatcher is being built.
     *
     * @param table     the frozen table to walk, one phase and id at a time
     * @param listeners the listener supplied for each phase, already null-checked and cloned
     * @param direction the direction this dispatcher reads, which is the only one it ever asks about
     * @throws IllegalArgumentException if some phase's listener does not implement an interface an
     *                                  id in that phase and direction is registered against
     */
    private static void requireListenersMatchEveryRegistration(final @NotNull ProtocolTable table,
                                                                final @NotNull PacketListener[] listeners,
                                                                final @NotNull PacketDirection direction) {
        for (int phaseIndex = 0; phaseIndex < table.phaseCount(); phaseIndex++) {
            final int idCount = table.idsIndexed(phaseIndex, direction);
            for (int packetId = 0; packetId < idCount; packetId++) {
                final Class<? extends PacketListener> required = table.listener(phaseIndex, direction, packetId);
                if (required == null) {
                    continue;
                }
                final PacketListener supplied = listeners[phaseIndex];
                if (!required.isInstance(supplied)) {
                    throw new IllegalArgumentException(
                            "Phase " + table.phase(phaseIndex).name() + " registers id " + packetId
                                    + " in direction " + direction + " against listener interface "
                                    + required.getName() + ", and the listener supplied for that "
                                    + "phase is " + supplied.getClass().getName()
                                    + ", which does not implement it. Every listener interface an "
                                    + "id in a phase dispatches to has to be implemented by the one "
                                    + "listener that phase is given.");
                }
            }
        }
    }

    /**
     * Returns the phase this connection is in.
     *
     * @return the phase every lookup is currently made in
     */
    public @NotNull PhaseId phase() {
        return this.phase;
    }

    /**
     * Returns where the packets of the phase this connection is in are handled.
     *
     * <p>Resolved once by {@link #enterPhase} out of what the phase was declared with, so this
     * answers a field read and never a map lookup, and it changes only when the connection changes
     * phase. A phase whose declaration named no mode answers {@link DispatchMode#EVENT_LOOP}.
     *
     * <p>What it is a statement about, and what it is not. Delivery takes this answer: a phase
     * answering {@link DispatchMode#ORDERED_OFFLOAD} has its packets handed to this dispatcher's
     * executor, and one answering {@link DispatchMode#EVENT_LOOP} is handled on the loop that read
     * the frame. What it does not say is that a packet of this phase was in fact handled off the
     * loop, because a dispatcher built without an executor handles every phase inline - so this is
     * the declaration and where it is honored, never a reading of the thread a particular packet
     * ran on.
     *
     * @return the dispatch mode the current phase was declared with
     */
    public @NotNull DispatchMode dispatchMode() {
        return this.dispatchMode;
    }

    /**
     * Returns whether this connection has already been ended by something its inbound side could not
     * carry on from.
     *
     * <p>{@code true} from the moment {@link #end} has run, after which every frame that still arrives
     * is released and discarded rather than dispatched, and after which this connection's next frame -
     * if there is ever another one - will never be decoded at all. A caller deciding whether a phase
     * change made against this dispatcher still means anything reads this first: the mechanism that
     * moves a connection's phase is this class's own {@link #enterPhase}, which resolves and writes
     * regardless of this flag, because refusing on it here would make one more thing for a caller
     * already on this connection's event loop to get wrong instead of one thing this method answers.
     *
     * @return {@code true} once this connection has been ended by this handler
     */
    public boolean refused() {
        return this.refused;
    }

    /**
     * Stops handing packets to listeners, because the connection is being closed by its own side.
     *
     * <p>Every frame that arrives from now on is released without being decoded, including the
     * frames of the read that is being delivered when this is called - the read that carried the
     * packet whose listener closed. Nothing is reported and nothing else changes: the phase stays
     * what it was, and {@link #refused()} still answers whether something went wrong. Called on the
     * connection's own event loop; a second call does nothing more.
     */
    public void stopDelivering() {
        this.stopped = true;
        endBacklog();
        releaseHeldFrames();
    }

    /**
     * Answers whether the phase this connection is in holds back frames while one of its packets is
     * with its listener, as {@link ReadPause} describes. Asked on the event loop by the check a late
     * encryption handover makes.
     *
     * @return {@code true} for a plaintext phase with a declared transition into an encrypted phase
     * @since 0.1.2
     */
    public boolean holdsFramesBackForAHandover() {
        return this.pausesReads;
    }

    /**
     * Returns the protocol this dispatcher reads, for the check a late encryption handover makes.
     *
     * @return the protocol
     * @since 0.1.2
     */
    public @NotNull Protocol protocol() {
        return this.protocol;
    }

    /**
     * Answers whether the phase this connection is in is a plaintext phase with no declared
     * transition into an encrypted phase - one in which an encryption handover is made without the
     * frames behind its packet being held back. Asked on the event loop by the check a late
     * encryption handover makes, which reports such a phase once.
     *
     * @return {@code true} for a plaintext phase none of whose declared transitions leads into an
     *         encrypted phase
     * @since 0.1.2
     */
    public boolean isAClearPhaseWithoutAnEncryptedNextPhase() {
        return !this.pausesReads && this.protocol.securityLevel(this.phase) == SecurityLevel.PLAINTEXT;
    }

    /**
     * Returns the plaintext phase without a declared transition into an encrypted phase out of which
     * this connection was moved into the phase it is in, if the phase it is in holds frames back, it
     * was entered outside the dispatch of a packet - by a task, not by a listener or a codec - and no
     * packet has been dispatched since. Asked on the event loop by the check a late encryption
     * handover makes: a handover made then, outside a read, is bound to a packet that was handled in
     * the phase returned here, so the frames behind that packet were not held back, and the check
     * reports it once.
     *
     * @return that phase, or {@code null} if the phase this connection is in was not entered that way
     *         or a packet has been dispatched since
     * @since 0.1.3
     */
    public @Nullable PhaseId unheldPhaseThisPhaseWasEnteredFrom() {
        return this.unheldPhaseEnteredFrom;
    }

    /**
     * Records whether a handler reading TLS records is ahead of the frame decoder right now, and if so
     * that whatever this connection reads from here on comes through TLS. Called on the event loop by
     * a handover once its check for plaintext waiting behind it has passed.
     *
     * @param pipeline         the connection's pipeline
     * @param frameDecoderSlot the slot the frame decoder is installed under
     * @since 0.1.2
     */
    public void trustTheTlsHandlersAheadOfFraming(final @NotNull ChannelPipeline pipeline,
                                                 final @NotNull String frameDecoderSlot) {
        this.frameDecoderSlot = frameDecoderSlot;
        if (!EncryptionGate.tlsHandlersAheadOf(pipeline, frameDecoderSlot).isEmpty()) {
            this.readsThroughTls = true;
        }
    }

    /**
     * Records, at the install and on the event loop, the slot the frame decoder sits in and whether a
     * handler reading TLS records - Netty's {@code SslHandler}, {@code SniHandler} or
     * {@code OptionalSslHandler} - is ahead of it.
     *
     * <p>Such a handler at the install is one of two things an uninstall asks before it passes on
     * what this connection holds behind a TLS handler; the other is what stood ahead of the frame
     * decoder when the first bytes reached it. Both are needed: a handler at the install may leave
     * again without the connection ever reading through TLS, as an {@code OptionalSslHandler} does for
     * a peer that starts none.
     *
     * @param pipeline         the connection's pipeline, with the framework's handlers in it
     * @param frameDecoderSlot the slot the frame decoder is installed under
     * @since 0.1.3
     */
    public void rememberTheTlsHandlersOfTheInstall(final @NotNull ChannelPipeline pipeline,
                                                  final @NotNull String frameDecoderSlot) {
        this.frameDecoderSlot = frameDecoderSlot;
        this.tlsHandlerAheadAtInstall = !EncryptionGate.tlsHandlersAheadOf(pipeline, frameDecoderSlot).isEmpty();
    }

    /**
     * Answers whether a handler reading TLS records sits ahead of the frame decoder although this
     * connection neither reads through TLS since its first bytes nor was handed over through a checked
     * handover - one the application added itself, typically right before handing the channel to
     * another protocol. Bytes this connection holds arrived in the clear before that handler existed,
     * and passing them on behind it would present them as though they had come through TLS.
     *
     * <p>A connection reads through TLS since its first bytes when a handler reading TLS records was
     * ahead of the frame decoder at the install and a handler that refuses anything else -
     * {@code SslHandler}, or {@code SniHandler} - was ahead of it when the first bytes reached it. An
     * {@code OptionalSslHandler} at the install is therefore trusted for a peer that started TLS, for
     * which it replaced itself by an {@code SslHandler}, and not for a peer that did not, for which
     * it left the pipeline.
     *
     * @param pipeline         the connection's pipeline
     * @param frameDecoderSlot the slot the frame decoder is installed under
     * @return {@code true} if such a handler is in place
     * @since 0.1.2
     */
    public boolean hasAnUntrustedTlsHandlerAheadOfFraming(final @NotNull ChannelPipeline pipeline,
                                                         final @NotNull String frameDecoderSlot) {
        if (this.readsThroughTls || EncryptionGate.tlsHandlersAheadOf(pipeline, frameDecoderSlot).isEmpty()) {
            return false;
        }
        if (!this.tlsHandlerAheadAtInstall) {
            return true;
        }
        // A pipeline with something else under the decoder's slot has no first bytes to ask about, and
        // is judged by the install alone.
        return pipeline.get(frameDecoderSlot) instanceof final FrameDecoder decoder
                && !decoder.readsThroughTls(pipeline, frameDecoderSlot);
    }

    /**
     * Answers how many frames are being held back, on the event loop. At a handover these are frames
     * the peer sent after the packet the handover is bound to.
     *
     * @return the number of frames held back
     * @since 0.1.2
     */
    public int heldFrames() {
        return this.held.size() + this.reclaimed.size();
    }

    /**
     * Answers, on the event loop, whether the caller is reached from inside the dispatch of a frame
     * that was held back: from the listener of that frame, where its phase is handled on the event
     * loop, or from its codec.
     *
     * <p>Asked by the check a late encryption handover makes. A held frame is dispatched from a task,
     * after the read that carried it, so the frame decoder no longer says that a read is being
     * delivered; but a handover made by the listener of that frame is made in the listener of the
     * packet it is bound to all the same. Everything the peer sent behind that packet is still held
     * back here, or still waiting in the frame decoder, so the check has it in front of it and need
     * not judge by the count of frames in the read, which also counts the frames ahead of the packet.
     * A handover that a listener queued runs as a task of its own and finds this {@code false}.
     *
     * @return {@code true} while a held frame is being dispatched synchronously on the call stack
     * @since 0.1.3
     */
    public boolean isDeliveringAHeldFrame() {
        return this.deliveringAHeldFrame;
    }

    /**
     * Answers whether nothing the peer sent can have reached a listener since the packet whose
     * listener was called last: reading is still paused for that packet, so every frame behind it is
     * held back or unread. It is so from the moment a packet of a phase that holds frames back pauses
     * the connection until the event loop has run what its listener queued, from a move into such a
     * phase that took packets back from the offload thread until the pause of that move ends, and
     * from a move a listener call asked for until the pause behind that move ends. A pause that no
     * packet opened - behind a move that no listener call asked for or that was declined, or behind a
     * move out of an offloaded phase while nothing of the connection was with the offload thread -
     * holds frames back as well, but is not such a window.
     *
     * <p>Outside that window a handover made from a task cannot be bound to a packet: whatever the
     * peer sent since the packet it was meant for has been read and handled.
     *
     * <p>The window is the listener call of that packet, told by the order of the event loop's
     * queue: it ends with a task queued the moment the listener returned, so a task queued later
     * runs outside it, also while a later packet is paused for. It has not begun while tasks queued
     * before the listener was called are still ahead on the event loop, nor while a packet handed
     * to the offload thread has not been taken by it.
     *
     * @return {@code true} while a pause of this connection has not been released and what the event
     *         loop runs was queued during the listener call of the packet paused for
     * @since 0.1.3
     */
    public boolean isInsideTheWindowOfAPacket() {
        final OrderedOffloadDispatcher.Backlog connectionBacklog = this.backlog;
        return this.readPause.outstanding() > this.unboundPauses && !this.fencePending
                && (connectionBacklog == null || !connectionBacklog.awaitsTheListener());
    }

    /**
     * Answers whether a listener of this connection, or the callback of a custom policy for
     * unexpected packets, is being called right now, on the event loop or on the offload thread.
     * Asked by a thread that asks for a move into a phase that holds frames back, once the frames
     * and packets behind this moment are held back: a move asked for during such a call is asked
     * for behind the packet of that call, and a handover queued behind the move is bound to it. A
     * move asked for while no call runs binds nothing; what the peer sent behind the last packet
     * has been handled by then. Any thread may ask.
     *
     * @return {@code true} while such a call is running
     * @since 0.1.3
     */
    public boolean isAListenerCallInProgress() {
        return this.listenerCalls.areRunning();
    }

    // Pauses reading for something that binds no handover to a packet, see unboundPauses, until the
    // event loop has run what was queued up to now.
    private void pauseWithoutAWindow(final @NotNull ChannelHandlerContext ctx) {
        this.unboundPauses++;
        this.readPause.pause(ctx.channel());
        this.readPause.resumeLater(ctx, () -> {
            this.unboundPauses--;
            afterListener(ctx);
        });
    }

    // Puts a task behind everything that waits on the event loop now, before a listener or a callback
    // is called there for a packet read in the clear. Until that task has run, what the loop runs was
    // queued before the call and so not by it; a handover among it is bound to no packet.
    private void fenceOffWhatWaitsOnTheLoop(final @NotNull ChannelHandlerContext ctx) {
        if (!this.aPhaseHoldsBack || this.fencePending || !readsInTheClear()) {
            return;
        }
        final EventExecutor loop = ctx.executor();
        if (ReadPause.waitingTasks(loop) == 0) {
            return;
        }
        this.fencePending = true;
        try {
            loop.execute(() -> this.fencePending = false);
        } catch (final RuntimeException theLoopIsGone) {
            // Nothing runs on it any more, a handover included.
        }
    }

    /**
     * Answers whether this connection has not yet passed any frame on: no listener and no policy for
     * unexpected packets has been called for it.
     *
     * @return {@code true} until the first frame is dispatched
     * @since 0.1.3
     */
    public boolean hasDispatchedNothing() {
        return !this.dispatchedAFrame;
    }

    /**
     * Answers whether what this connection reads in its current phase can have travelled in the
     * clear: the phase is declared below {@link SecurityLevel#ENCRYPTED}, and no checked handover has
     * put a handler reading TLS records ahead of the frame decoder yet.
     *
     * @return {@code true} if packets of the current phase may have arrived unprotected
     * @since 0.1.3
     */
    public boolean readsInTheClear() {
        return !this.readsThroughTls && !this.protocol.securityLevel(this.phase).isAtLeast(SecurityLevel.ENCRYPTED);
    }

    /**
     * Records that a thread other than the event loop asked for a move into a phase that holds
     * frames back, before that thread's call returns. Until the event loop has made the move, a
     * frame that would be handed to a listener on the event loop is held back instead: the peer sent
     * it behind the packet the move was asked for, and its listener would run ahead of the move.
     * Frames of an offloaded phase are handed to the backlog as before, which the same call
     * suspended.
     *
     * <p>Any thread may call this. Each call is answered by exactly one call of
     * {@link #theMoveAskedForWasCarriedOut(ChannelHandlerContext, boolean)}.
     *
     * @since 0.1.3
     */
    public void aMoveWasAskedFor() {
        this.movesAsked.asked();
    }

    /**
     * Records, on the event loop, that a move asked for through {@link #aMoveWasAskedFor()} has been
     * made, declined or discarded, and pauses the connection until the event loop has run what was
     * queued up to now. Frames held back since the move was asked for are passed on after that
     * pause, in the phase the connection is in by then, unless a handover queued meanwhile refuses
     * them.
     *
     * <p>Only a move that was made, and asked for during a listener call of this connection, binds a
     * handover queued behind it to the packet of that call: such a handover finds the connection
     * paused, which is what tells it from one made later. A move asked for while no listener call
     * ran comes after whatever the peer sent behind the last packet had been handled, and a declined
     * move enters nothing; the pause behind either holds frames back all the same, but a handover
     * made during it is bound to no packet and is refused.
     *
     * @param ctx          the context of this dispatcher, or {@code null} if it has left the
     *                     pipeline, in which case only the request is counted off
     * @param bindsAPacket whether the move was made and was asked for during a listener call of
     *                     this connection, see {@link #isAListenerCallInProgress()}
     * @since 0.1.3
     */
    public void theMoveAskedForWasCarriedOut(final @Nullable ChannelHandlerContext ctx,
                                             final boolean bindsAPacket) {
        this.movesAsked.answered();
        if (ctx == null || ctx.isRemoved()) {
            return;
        }
        if (!bindsAPacket) {
            pauseWithoutAWindow(ctx);
            return;
        }
        if (this.pausesReads) {
            // What followed the request is held back, so this is not the move a task made on its own.
            this.unheldPhaseEnteredFrom = null;
        }
        this.readPause.pause(ctx.channel());
        this.readPause.resumeLater(ctx, () -> afterListener(ctx));
    }

    // Whether a frame arriving now would be handed to a listener on the event loop although another
    // thread asked for a move into a phase that holds frames back and the move is not made yet.
    private boolean waitsForAMoveAskedFor() {
        return this.movesAsked.isOutstanding()
                && !(this.dispatchMode == DispatchMode.ORDERED_OFFLOAD && this.offload != null
                && this.backlog != null);
    }

    /**
     * Discards the frames held back without passing any of them on, and stops this dispatcher from
     * passing on anything that arrives later, because a handover found them: they were read in the
     * clear after the packet the handover is bound to. Called on the event loop; closing the
     * connection is the caller's.
     * @since 0.1.2
     */
    public void refuseHeldFrames() {
        this.refused = true;
        endBacklog();
        releaseHeldFrames();
    }

    // Takes the next held frame, or null, and keeps the count of held bytes with it.
    private @Nullable ByteBuf pollHeld() {
        final ByteBuf frame = this.held.poll();
        if (frame != null) {
            this.heldBytes -= heldCost(frame);
        }
        return frame;
    }

    /**
     * Returns what one frame held back counts against the phase's offload queue limit: its readable
     * bytes, and {@link #LEAST_HELD_FRAME_COST} for an empty frame.
     *
     * <p>An empty frame is no packet - it is refused with {@code AC2004} once it is dispatched - but
     * until then it is held like any other, and each one held takes a place in {@link #held}. Counted
     * by its length alone it would cost nothing, and a peer could have a connection hold any number
     * of them behind a pause or a move asked for, below a limit that never moves. The offload queue
     * needs no such floor, because a frame reaches it only as a packet, which carries at least the
     * byte of its id.
     *
     * <p>The frame is not read while it is held, so this is the same when it is added and when it is
     * taken out again.
     *
     * @param frame a frame that is held back, or is about to be
     * @return what it counts against the limit, at least one
     */
    private static int heldCost(final @NotNull ByteBuf frame) {
        return Math.max(frame.readableBytes(), LEAST_HELD_FRAME_COST);
    }

    /**
     * Releases every frame held back, undelivered.
     */
    private void releaseHeldFrames() {
        this.reclaimed.clear();
        this.reclaimedBytes = 0;
        ByteBuf frame;
        while ((frame = pollHeld()) != null) {
            frame.release();
        }
    }

    /**
     * Releases a pause once the listener of a packet that paused has returned and the event loop has
     * run what it queued, passes on the frames held back meanwhile in order until one of them pauses
     * again, and turns reading on once nothing is outstanding and nothing is held back.
     *
     * @param ctx the context of this dispatcher's own connection
     */
    private void afterListener(final @NotNull ChannelHandlerContext ctx) {
        if (!this.readPause.release()) {
            return;
        }
        // First what was taken back from the offload thread: it was read ahead of the held frames.
        handBackWhatWasReclaimed();
        ByteBuf frame;
        while (!this.readPause.isHolding() && !waitsForAMoveAskedFor() && (frame = pollHeld()) != null) {
            try {
                if (!this.refused && !this.stopped) {
                    // Set around this one synchronous call only, so that a handover made by the
                    // listener of this frame is judged as one made in the listener of its packet,
                    // and one made from any task - a queued one included - is not.
                    this.deliveringAHeldFrame = true;
                    try {
                        dispatch(ctx, frame);
                    } finally {
                        this.deliveringAHeldFrame = false;
                    }
                }
            } finally {
                frame.release();
            }
        }
        if (this.refused || this.stopped) {
            releaseHeldFrames();
        }
        if (this.held.isEmpty()) {
            this.readPause.restore(ctx.channel(), this.refused || this.stopped);
        }
    }

    /**
     * Passes the frames still held back on to the next handler when this dispatcher leaves the
     * pipeline of an open channel, and gives reading back.
     *
     * <p>A dispatcher leaves an open channel through {@code ConnexChannel.uninstall}, which hands
     * the channel to whatever the application installed behind the framework's handlers - another
     * protocol, typically, from the listener of the packet that ends this one. The frames held back
     * then are what the peer sent after that packet, so they belong to whatever reads the channel
     * next, exactly as the bytes the frame decoder gives up on its way out do. They are passed on
     * in arrival order as one read of raw bytes, each with its length prefix written back in front of
     * it, so the stream the next handler sees is the stream the peer wrote - as far as no handler in the
     * user slot changed the frames on their way here; the frame decoder, removed
     * after this dispatcher, passes on whatever followed them. Reading is turned back on if this
     * dispatcher turned it off, because nothing of this framework is left to turn it on again.
     *
     * <p>A dispatcher that ended the connection, one whose connection is being closed by its own
     * side, and one removed from a channel that is no longer open - the channel's teardown - pass
     * nothing on and release the held frames instead. So does one of a connection that read in the
     * clear, in front of whose frame decoder a handler reading TLS records was put without a checked
     * handover: the
     * held frames arrived in the clear before that handler existed, and passed on behind it they
     * would read as though they had come through TLS. {@code ConnexChannel.uninstall} refuses the
     * connection in that case before this dispatcher is removed.
     *
     * @param ctx the context of this dispatcher's own connection
     * @since 0.1.2
     */
    @Override
    public void handlerRemoved(final @NotNull ChannelHandlerContext ctx) {
        final boolean ending = this.refused || this.stopped || !ctx.channel().isOpen();
        final boolean behindAnUntrustedTlsHandler = this.frameDecoderSlot != null
                && hasAnUntrustedTlsHandlerAheadOfFraming(ctx.pipeline(), this.frameDecoderSlot);
        if (!ending && !behindAnUntrustedTlsHandler) {
            // Decoded packets cannot be passed on as bytes. They go to the listener they were
            // decoded for, as they would have had this connection not paused in between.
            reclaimWhatASuspendedBacklogLeft();
            handBackWhatWasReclaimed();
        }
        if (ending || this.held.isEmpty() || behindAnUntrustedTlsHandler) {
            releaseHeldFrames();
        } else {
            final ByteBuf stream = ctx.alloc().buffer();
            ByteBuf frame;
            try {
                while ((frame = pollHeld()) != null) {
                    try {
                        PacketBuffer.wrapping(stream).writeVarInt(frame.readableBytes());
                        stream.writeBytes(frame);
                    } finally {
                        frame.release();
                    }
                }
            } catch (final RuntimeException failure) {
                stream.release();
                releaseHeldFrames();
                throw failure;
            }
            ctx.fireChannelRead(stream);
            ctx.fireChannelReadComplete();
        }
        this.readPause.giveUp(ctx.channel(), ending);
    }

    /**
     * Records on this connection's backlog that the connection has ended, so that packets still
     * waiting for an offloaded listener are skipped unless their phase declared delivery after close.
     */
    private void endBacklog() {
        final OrderedOffloadDispatcher.Backlog connectionBacklog = this.backlog;
        if (connectionBacklog != null) {
            connectionBacklog.end();
        }
    }

    /**
     * Records that the channel has closed, so that packets still waiting for an offloaded listener
     * are skipped unless their phase declared delivery after close, and passes the event on.
     *
     * @param ctx the context of this dispatcher's own connection
     * @throws Exception never thrown here; declared because the overridden method declares it
     */
    @Override
    public void channelInactive(final @NotNull ChannelHandlerContext ctx) throws Exception {
        endBacklog();
        // Nothing is going to enter the phase a listener asked for. What it left waiting goes back
        // to its tasks, which skip it or, for a phase that delivers after close, deliver it.
        reclaimWhatASuspendedBacklogLeft();
        if (!this.readPause.isHolding()) {
            handBackWhatWasReclaimed();
        }
        super.channelInactive(ctx);
    }

    /**
     * Moves this connection into another phase, resolving everything the per-packet path will read.
     *
     * <p>The index, the phase's declared attributes and the listener are all worked out here, which
     * is the whole reason dispatch can be array reads and field reads alone. It is called on the
     * connection's own event loop and from nowhere else: nothing here is coordinated, so a call from
     * another thread would publish a phase some event loop may never see.
     *
     * <p>The attributes are read as one value rather than one lookup per attribute, so a phase
     * change costs the protocol one map lookup whatever a declaration carries.
     *
     * <p>Nothing is written until all three have been resolved, so a phase this table does not hold
     * leaves the connection in the phase it was already in rather than half-way into a new one.
     *
     * @param phase the phase to enter
     * @throws NullPointerException     if the phase is {@code null}
     * @throws IllegalArgumentException if this connection's table holds no such phase, which is a
     *                                  mistake in the code asking for the change rather than
     *                                  anything a peer can provoke
     */
    public void enterPhase(final @NotNull PhaseId phase) {
        enterPhase(phase, null);
    }

    /**
     * Moves this connection into another phase as {@link #enterPhase(PhaseId)} does, and, given this
     * handler's context, makes a move into a phase that holds frames back cover the packets that
     * still wait for the offload thread, see {@link #holdBackWhatWaitsForTheOffloadThread}.
     *
     * <p>The context is the caller's to look up and is used for this call alone; nothing here keeps
     * it. Without one the move is made and nothing is paused.
     *
     * @param phase the phase to enter
     * @param ctx   the context of this dispatcher in its connection's pipeline, or {@code null} if
     *              the dispatcher is in none
     * @throws NullPointerException     if the phase is {@code null}
     * @throws IllegalArgumentException if this connection's table holds no such phase
     * @since 0.1.3
     */
    public void enterPhase(final @NotNull PhaseId phase, final @Nullable ChannelHandlerContext ctx) {
        Objects.requireNonNull(phase, "phase");
        final int index = this.table.phaseIndex(phase);
        final PhaseAttributes declared = this.protocol.attributes(phase);
        final PacketListener target = this.listeners[index];
        final boolean pauses = ReadPause.pausesReads(this.protocol, phase, declared);
        final PhaseId leaving = this.phase;
        final boolean holdsFromHere = pauses && !this.pausesReads;
        final boolean leavesAnOffloadedPhase = this.dispatchMode == DispatchMode.ORDERED_OFFLOAD;
        if (!pauses) {
            this.unheldPhaseEnteredFrom = null;
        } else if (leaving != null && !this.pausesReads
                && this.protocol.securityLevel(leaving) == SecurityLevel.PLAINTEXT) {
            // Remembered until dispatch decides the hold behind a packet, which is at once when a
            // listener or a codec made this call. See the field.
            this.unheldPhaseEnteredFrom = leaving;
        }
        this.phase = phase;
        this.phaseIndex = index;
        this.policy = declared.policy();
        this.dispatchMode = declared.dispatchMode();
        this.offloadQueueLimit = declared.offloadQueueLimit();
        this.deliversAfterClose = declared.deliversAfterClose();
        this.listener = target;
        this.pausesReads = pauses;
        if (holdsFromHere) {
            holdBackWhatWaitsForTheOffloadThread(ctx, leavesAnOffloadedPhase);
        } else {
            reclaimWhatASuspendedBacklogLeft();
            if (!this.readPause.isHolding()) {
                handBackWhatWasReclaimed();
            }
        }
    }

    /**
     * Answers whether a connection of the protocol holds frames back in the phase: a plaintext phase
     * with a declared transition into an encrypted phase. Reads the protocol alone, so any thread may
     * ask.
     *
     * @param protocol the protocol
     * @param phase    the phase
     * @return {@code true} if the protocol declares the phase and it holds frames back
     * @since 0.1.3
     */
    public static boolean holdsFramesBackIn(final @NotNull Protocol protocol, final @NotNull PhaseId phase) {
        return protocol.phases().contains(phase)
                && ReadPause.pausesReads(protocol, phase, protocol.attributes(phase));
    }

    /**
     * Makes the move into a phase that holds frames back, out of one that does not, cover what the
     * offload thread has not handled yet.
     *
     * <p>A listener on the offload thread cannot move the connection itself; the move is made here on
     * the event loop, by a task, while that listener still runs or after it returned. Whatever the
     * peer sent behind that listener's packet was read meanwhile in the phase being left, which holds
     * nothing back, and waits in the offload thread's queue. Left there, it would be handed to the
     * listener of the phase being left before a handover the listener queued has run. So the packets
     * that still wait are taken back into {@link #reclaimed}, reading is paused, and the pause ends
     * the way one of an offloaded packet does: a task sent through the offload thread - behind the
     * listener call, so after everything it queues on the event loop - queues the resume there.
     * Frames that arrive meanwhile are held back as in any pause.
     *
     * <p>Done when the phase being left is offloaded, or while any packet of this connection is still
     * with the offload thread. A move out of a phase on the event loop with nothing offloaded waiting
     * is left to {@link #dispatch}, which decides when the listener has returned.
     *
     * @param ctx                    the context of this dispatcher's own connection, or
     *                               {@code null} if the caller had none
     * @param leavesAnOffloadedPhase whether the phase being left is handled on the offload thread
     */
    private void holdBackWhatWaitsForTheOffloadThread(final @Nullable ChannelHandlerContext ctx,
                                                      final boolean leavesAnOffloadedPhase) {
        final OrderedOffloadDispatcher.Backlog connectionBacklog = this.backlog;
        final EventExecutor offloadTo = this.offload;
        if (connectionBacklog == null || offloadTo == null) {
            return;
        }
        if (ctx == null) {
            // Nothing to pause with. What a suspended backlog left goes back to its tasks.
            reclaimWhatASuspendedBacklogLeft();
            handBackWhatWasReclaimed();
            return;
        }
        // A packet of the connection is with the offload thread - waiting, or with its listener -
        // so the move comes behind it and before whatever the peer sent after it was handled.
        final boolean aPacketIsWithTheOffloadThread = connectionBacklog.pending() > 0;
        final boolean somethingIsWithTheOffloadThread =
                connectionBacklog.isSuspended() || aPacketIsWithTheOffloadThread;
        if (!leavesAnOffloadedPhase && !somethingIsWithTheOffloadThread) {
            return;
        }
        reclaimWhatASuspendedBacklogLeft();
        connectionBacklog.reclaim(this::keepReclaimed);
        if (aPacketIsWithTheOffloadThread) {
            // The move was made while a packet was still with the offload thread; what follows is
            // held back, so this is not the move a task made on its own.
            this.unheldPhaseEnteredFrom = null;
        } else {
            // Nothing of the connection was with the offload thread: the packets read so far have
            // all been handled, so this pause holds frames back but binds no handover to a packet.
            // A move a listener call asked for opens its own window once it has been made, see
            // theMoveAskedForWasCarriedOut.
            this.unboundPauses++;
        }
        final boolean bound = aPacketIsWithTheOffloadThread;
        this.readPause.pause(ctx.channel());
        final Runnable resume = () -> this.readPause.resumeLater(ctx, () -> {
            if (!bound) {
                this.unboundPauses--;
            }
            afterListener(ctx);
        });
        try {
            connectionBacklog.execute(offloadTo, resume);
        } catch (final RuntimeException thePoolHasStopped) {
            resume.run();
        }
    }

    /**
     * Takes back what a suspended backlog left in its places, see
     * {@link OrderedOffloadDispatcher.Backlog#suspend()}, and lets the backlog deliver again.
     */
    private void reclaimWhatASuspendedBacklogLeft() {
        final OrderedOffloadDispatcher.Backlog connectionBacklog = this.backlog;
        if (connectionBacklog != null && connectionBacklog.isSuspended()) {
            connectionBacklog.reclaim(this::keepReclaimed);
        }
    }

    // Keeps one packet taken back from the offload thread's queue, in a place of its own.
    private void keepReclaimed(final OrderedOffloadDispatcher.Backlog.@NotNull Waiting<?> place,
                               final @NotNull Object packet) {
        final OffloadedPacket waited = (OffloadedPacket) place;
        this.reclaimed.add(new OffloadedPacket(waited.ctx, (Packet<?>) packet, waited.listener,
                waited.frameBytes, waited.isKeptAfterTheEnd(), false));
        this.reclaimedBytes += waited.frameBytes;
    }

    /**
     * Hands the packets in {@link #reclaimed} to the offload thread again, in order, for the listener
     * they were decoded for; or drops them if this connection was refused or stopped meanwhile.
     *
     * <p>Called when no pause is outstanding. After a pause the tasks they were taken from have run
     * and given their count back - the resume that leads here went through the offload thread behind
     * them - so the count taken here is the one they held before. They were inside the limits when
     * they were first handed over, so the count is taken without asking again.
     */
    private void handBackWhatWasReclaimed() {
        final OrderedOffloadDispatcher.Backlog connectionBacklog = this.backlog;
        final EventExecutor offloadTo = this.offload;
        OffloadedPacket place;
        while ((place = this.reclaimed.poll()) != null) {
            this.reclaimedBytes -= place.frameBytes;
            if (this.refused || this.stopped || connectionBacklog == null || offloadTo == null) {
                continue;
            }
            connectionBacklog.reserveAgain(place.frameBytes);
            connectionBacklog.park(place);
            try {
                connectionBacklog.execute(offloadTo, place);
            } catch (final RuntimeException thePoolHasStopped) {
                connectionBacklog.withdraw(place);
                connectionBacklog.release();
                connectionBacklog.releaseBytes(place.frameBytes);
            }
        }
    }

    /**
     * Reads one frame as one packet and hands it to this phase's listener, or takes the policy path
     * because the phase registers nothing under the id it carried.
     *
     * <p>The frame is released before this method returns, whichever of those two happened and
     * whether or not anything threw. A message that is not a {@link ByteBuf} is not this handler's -
     * it is passed on untouched and this method does not release it, because whoever produced it
     * decides who owns it. That message does not necessarily stay unreleased: this class is the
     * engine's last inbound handler, but it is not necessarily the last handler in the pipeline a
     * connection installs, and a message that reaches the tail unclaimed is released there by
     * {@code DefaultChannelPipeline.onUnhandledInboundMessage} if it happens to be reference-counted.
     *
     * @param ctx     the context of this dispatcher's own connection, never handed outside the
     *                framework
     * @param message the frame the framing layer cut, or something another handler produced
     */
    @Override
    public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object message) {
        if (!(message instanceof final ByteBuf frame)) {
            ctx.fireChannelRead(message);
            return;
        }
        if (!this.refused && !this.stopped
                && (this.readPause.isHolding() || !this.held.isEmpty() || waitsForAMoveAskedFor())) {
            // Held back, not dispatched: a packet of a phase that can lead into encryption is still
            // with its listener, and a handover it queued has not run yet. Kept in arrival order
            // behind what is already held, and owned here until passed on or discarded.
            final int frameBytes = frame.readableBytes();
            final int frameCost = heldCost(frame);
            // Held frames and packets taken back from the offload thread are counted together.
            final long waiting = this.heldBytes + this.reclaimedBytes;
            if (waiting > 0 && waiting + frameCost > this.offloadQueueLimit) {
                frame.release();
                end(ctx, new ProtocolViolationException(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG,
                        "This connection holds back " + waiting + " bytes of packets of phase "
                                + this.phase.name() + " until its listener has returned, so a frame of "
                                + frameBytes + " bytes is refused rather than held behind them: the phase "
                                + "allows " + this.offloadQueueLimit + " bytes to wait."));
                return;
            }
            this.held.add(frame);
            this.heldBytes += frameCost;
            return;
        }
        try {
            if (!this.refused && !this.stopped) {
                dispatch(ctx, frame);
            }
        } finally {
            frame.release();
        }
    }

    /**
     * Reads the id, resolves it and either delivers the packet or refuses it.
     *
     * <p>One {@code try} around the whole of it, and one place that ends the connection, because
     * every way this can fail means the same thing: this connection has stopped being one whose next
     * frame is worth reading. A listener throwing is caught here rather than left to the pipeline,
     * which would log it and read on. The handover to an offload executor is inside that same
     * {@code try} for the same reason and for one more: an executor that refuses the task says so by
     * throwing out of the handover, and the connection that could not reach its own thread ends
     * exactly as one whose listener threw - without this method naming the refusal's type, which
     * would put a class the lookup path may not depend on into this class's constant pool.
     *
     * @param ctx   the context of the connection this frame arrived on
     * @param frame the frame's payload, released by the caller
     */
    private void dispatch(final @NotNull ChannelHandlerContext ctx, final @NotNull ByteBuf frame) {
        // Read once, before anything below runs, and used for the whole of this dispatch: a frame is
        // one position in the stream and has to be resolved, decoded and delivered against the one
        // phase in force at that position - never against whatever this connection has since moved
        // into. A codec's decode() is application code and this framework hands it nothing that stops
        // it from reaching a live Connection and calling enterPhase from inside its own call, the way
        // a listener already legitimately can; if that happened, reading this.phase/this.phaseIndex/
        // this.listener/this.dispatchMode again afterwards would resolve the rest of this same frame
        // against the phase being entered rather than the one it arrived in - and for the mode that
        // would mean a packet decoded in an offloaded phase being handled on the loop, or the other
        // way round, because a codec moved the connection on mid-frame.
        final int dispatchPhaseIndex = this.phaseIndex;
        final PhaseId dispatchPhase = this.phase;
        final UnexpectedPacketPolicy dispatchPolicy = this.policy;
        final PacketListener dispatchListener = this.listener;
        final DispatchMode dispatchModeOfThisFrame = this.dispatchMode;
        final boolean pausesReadsForThisFrame = this.pausesReads;
        final int queueLimitOfThisFrame = this.offloadQueueLimit;
        final boolean deliverAfterCloseOfThisFrame = this.deliversAfterClose;
        final int frameBytes = frame.readableBytes();
        this.dispatchedAFrame = true;
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(frame);
            final int packetId = buffer.readVarInt();
            final Codec<? extends Packet<?>> codec =
                    this.table.codec(dispatchPhaseIndex, this.direction, packetId);
            if (codec == null) {
                final boolean callsBack = dispatchPolicy instanceof UnexpectedPacketPolicy.Custom;
                if (callsBack) {
                    fenceOffWhatWaitsOnTheLoop(ctx);
                }
                final int waitingBefore = callsBack && pausesReadsForThisFrame
                        ? ReadPause.waitingTasks(ctx.executor()) : 0;
                if (callsBack) {
                    this.listenerCalls.entered();
                }
                try {
                    unexpected(ctx, packetId, dispatchPhase, dispatchPolicy);
                } finally {
                    if (callsBack) {
                        this.listenerCalls.left();
                    }
                    // The callback of a custom policy is called on the event loop for a packet of the
                    // peer, as a listener is, and is judged the same way: what the peer sent behind
                    // that packet is held back until the event loop has run what the callback queued.
                    final boolean enteredAPhaseThatPauses = !pausesReadsForThisFrame && this.pausesReads;
                    if (callsBack && !this.refused && !this.stopped && (enteredAPhaseThatPauses
                            || pausesReadsForThisFrame && ReadPause.mayHaveQueued(ctx.executor(), waitingBefore))) {
                        this.unheldPhaseEnteredFrom = null;
                        this.readPause.pause(ctx.channel());
                        this.readPause.resumeLater(ctx, () -> afterListener(ctx));
                    }
                }
                return;
            }
            final Packet<?> packet = decodeNamingThePacket(codec, buffer, dispatchPhase, packetId);
            if (packet == null) {
                throw new NullPointerException(
                        "The codec " + codec + " registered for packet id " + packetId
                                + " in phase " + dispatchPhase.name() + " decoded null, which violates "
                                + "its contract of returning a non-null packet.");
            }
            requireFrameFullyConsumed(codec, packetId, buffer, dispatchPhase);
            final EventExecutor offloadTo = this.offload;
            // Read as a pair because they are written as one: a dispatcher built with an executor
            // has a backlog and one built without has neither, and reading both here is what lets
            // the handover below take a place on it without asking again whether there is one.
            final OrderedOffloadDispatcher.Backlog connectionBacklog = this.backlog;
            if (dispatchModeOfThisFrame == DispatchMode.ORDERED_OFFLOAD && offloadTo != null
                    && connectionBacklog != null) {
                // Whether the frames behind this packet are held back is decided here, after the codec
                // ran, and not by the phase alone in which the frame arrived: a codec that moved the
                // connection into a phase that pauses has the packet paused for as well. An offloaded
                // listener cannot move the connection itself; it is refused with AC4012.
                final boolean pausesReadsBehindThisFrame = pausesReadsForThisFrame || this.pausesReads;
                if (pausesReadsBehindThisFrame) {
                    this.unheldPhaseEnteredFrom = null;
                }
                handOver(ctx, packet, dispatchListener, offloadTo, connectionBacklog, dispatchPhase,
                        packetId, frameBytes, queueLimitOfThisFrame, deliverAfterCloseOfThisFrame,
                        pausesReadsBehindThisFrame);
            } else {
                fenceOffWhatWaitsOnTheLoop(ctx);
                final int waitingBefore = pausesReadsForThisFrame ? ReadPause.waitingTasks(ctx.executor()) : 0;
                this.listenerCalls.entered();
                try {
                    deliver(packet, dispatchListener);
                } finally {
                    this.listenerCalls.left();
                    // Decided now that the listener has returned, with the phase it left the
                    // connection in. A packet of a phase that pauses does so if a task may have been
                    // queued meanwhile. A packet of any other phase whose listener, or whose codec,
                    // moved the connection into a phase that pauses always does: the tasks waiting
                    // were not counted before it, and the listener may have queued the handover in
                    // the same call. Deciding by the phase the frame arrived in would pass the frames
                    // behind this packet on in the phase just entered, ahead of that handover.
                    final boolean enteredAPhaseThatPauses = !pausesReadsForThisFrame && this.pausesReads;
                    if (pausesReadsForThisFrame || enteredAPhaseThatPauses) {
                        this.unheldPhaseEnteredFrom = null;
                    }
                    if (enteredAPhaseThatPauses
                            || pausesReadsForThisFrame && ReadPause.mayHaveQueued(ctx.executor(), waitingBefore)) {
                        // After the listener returned, so reading it turned off itself stays off, and
                        // with the resume queued behind whatever it queued: a handover deferred
                        // through channel.eventLoop().execute(...) runs before any further frame is
                        // passed on, and before the next socket read of Netty's read loop.
                        this.readPause.pause(ctx.channel());
                        this.readPause.resumeLater(ctx, () -> afterListener(ctx));
                    }
                }
            }
        } catch (final Throwable failure) {
            end(ctx, failure);
        }
    }

    /**
     * Decodes one packet, and gives a violation the codec raised without naming the packet the
     * phase, direction and id this dispatcher read it under.
     *
     * <p>A {@link PacketBuffer} cannot know which packet it is reading, so a bounded read that
     * refuses a field raises a violation with no {@linkplain ProtocolViolationException#context()
     * context}, and so does a combinator that refuses a value. This is the one place that knows all
     * three, so the violation is raised again here with the same code and sentence, the context
     * added and the original kept as the cause. A violation that already names a packet is passed on
     * as it is: whoever raised it chose what it names.
     *
     * @param codec         the codec registered for the id
     * @param buffer        the view of the frame, positioned after the id
     * @param dispatchPhase the phase this frame's dispatch was resolved against
     * @param packetId      the id the frame carried
     * @return what the codec decoded, unchecked
     * @throws ProtocolViolationException what the codec raised, with the packet named where it was
     *                                    not
     */
    private @Nullable Packet<?> decodeNamingThePacket(final @NotNull Codec<? extends Packet<?>> codec,
                                                      final @NotNull PacketBuffer buffer,
                                                      final @NotNull PhaseId dispatchPhase,
                                                      final int packetId) {
        try {
            return codec.decode(buffer);
        } catch (final ProtocolViolationException violation) {
            if (violation.context().isPresent()) {
                throw violation;
            }
            throw new ProtocolViolationException(violation.code(), sentenceOf(violation),
                    dispatchPhase, this.direction, packetId, violation);
        }
    }

    /**
     * Returns the sentence a violation without a context was raised with, without the code its
     * message starts with.
     *
     * @param violation a violation whose context is empty
     * @return the caller's own sentence, or the whole message if it does not start with the code
     */
    private static @NotNull String sentenceOf(final @NotNull ProtocolViolationException violation) {
        final String message = Objects.requireNonNull(violation.getMessage(), "message");
        final String prefix = violation.code() + " ";
        if (message.startsWith(prefix) && message.length() > prefix.length()) {
            return message.substring(prefix.length());
        }
        return message;
    }

    /**
     * Hands one decoded packet to this connection's offload thread, or refuses it because this
     * connection is already as far behind as it is allowed to get.
     *
     * <p>The place on the backlog is taken before the executor is asked to take anything, which is
     * what makes the refusal this connection's own rather than whichever connection happened to hand
     * over next: the count is per connection, so a peer that outruns its own listener is told
     * {@code AC4013} and every other connection sharing that thread carries on. A bound checked
     * after the handover, or held by the thread's own queue, would refuse the wrong connection.
     *
     * <p>A place taken for a packet the executor then refuses is given back here rather than by the
     * task, because there is no task: the handover threw instead of queueing one, and nothing will
     * run a {@code finally} for a packet that never left this thread. The refusal is rethrown to the
     * one place that ends this connection, which is what a pool that has stopped means for the
     * connection whose packets were going to it.
     *
     * @param ctx               the context of the connection this packet arrived on
     * @param packet            the packet the codec produced
     * @param dispatchListener  the listener the phase this packet arrived in dispatches to
     * @param offloadTo         the one thread this connection's offloaded packets are handled on
     * @param connectionBacklog this connection's own count of packets handed over and not yet
     *                          handled, which is what the place is taken on
     * @param dispatchPhase     the phase this frame's dispatch was resolved against
     * @param packetId          the id the frame carried, named in the refusal
     * @param frameBytes        the length of the frame the packet was decoded from
     * @param queueLimit        the offload queue limit of the phase the packet arrived in
     * @param deliverAfterClose whether that phase declared delivery after close
     * @param pauseReads        whether the phase stops this connection from reading until the
     *                          listener has returned and the event loop has run what it queued, see
     *                          {@link ReadPause}
     * @throws ProtocolViolationException {@code AC4013} if this connection already holds
     *                                    {@link OrderedOffloadDispatcher#MAX_PENDING_PACKETS_PER_CONNECTION}
     *                                    packets that have been handed over and not yet handled, or
     *                                    if the bytes of this frame would take what waits past the
     *                                    queue limit of its phase
     */
    private void handOver(final @NotNull ChannelHandlerContext ctx,
                          final @NotNull Packet<?> packet,
                          final @NotNull PacketListener dispatchListener,
                          final @NotNull EventExecutor offloadTo,
                          final OrderedOffloadDispatcher.@NotNull Backlog connectionBacklog,
                          final @NotNull PhaseId dispatchPhase,
                          final int packetId,
                          final int frameBytes,
                          final int queueLimit,
                          final boolean deliverAfterClose,
                          final boolean pauseReads) {
        if (!connectionBacklog.reserve()) {
            throw new ProtocolViolationException(
                    Diagnostics.OFFLOAD_BACKLOG_TOO_LONG,
                    "This connection has handed "
                            + OrderedOffloadDispatcher.MAX_PENDING_PACKETS_PER_CONNECTION
                            + " packets of phase " + dispatchPhase.name()
                            + " to the thread that handles them that are still waiting to be handled, "
                            + "so packet id " + packetId + " is refused rather than queued "
                            + "behind them.",
                    dispatchPhase, this.direction, packetId);
        }
        if (!connectionBacklog.reserveBytes(frameBytes, queueLimit)) {
            connectionBacklog.release();
            throw new ProtocolViolationException(
                    Diagnostics.OFFLOAD_BACKLOG_TOO_LONG,
                    "This connection has " + connectionBacklog.pendingBytes() + " bytes of packets of "
                            + "an offloaded phase waiting to be handled, so packet id " + packetId
                            + " of phase " + dispatchPhase.name() + " with " + frameBytes
                            + " bytes is refused rather than queued behind them: the phase allows "
                            + queueLimit + " bytes to wait.",
                    dispatchPhase, this.direction, packetId);
        }
        // The task holds the packet in a place the backlog can reach: an end of this connection
        // empties it, so the packet does not stay in the queue of a thread that is busy elsewhere.
        final OffloadedPacket place =
                new OffloadedPacket(ctx, packet, dispatchListener, frameBytes, deliverAfterClose, pauseReads);
        connectionBacklog.park(place);
        if (pauseReads) {
            // Until the offload thread takes the packet, what the event loop runs was not queued by
            // its listener.
            connectionBacklog.awaitTheListenerOf(place);
        }
        try {
            connectionBacklog.execute(offloadTo, place);
        } catch (final Throwable theExecutorWouldNotTakeIt) {
            connectionBacklog.withdraw(place);
            connectionBacklog.release();
            connectionBacklog.releaseBytes(frameBytes);
            throw theExecutorWouldNotTakeIt;
        }
        if (pauseReads) {
            // After the hand-off succeeded and still on the event loop, so the resume the offload
            // thread queues once the listener returns always finds the pause it undoes.
            this.readPause.pause(ctx.channel());
        }
    }

    /**
     * Hands a packet to the listener on this connection's offload thread, and brings a failure back
     * to the event loop.
     *
     * <p>The one piece of this class that runs anywhere but the event loop, and it reads no field of
     * this class at all: the packet and the listener it is handed were resolved on the loop against
     * the phase the frame arrived in, and nothing else is needed to hand one to the other.
     *
     * <p>A listener that throws is answered where every other failure is answered, which means
     * getting back onto the event loop first. {@link #end} turns auto-read off, writes the flag that
     * makes every later frame a discarded one and edits the pipeline, and doing any of that from an
     * offload thread would be the first write to this connection's state from somewhere other than
     * its own loop. The consequence a reader has to know: between the throw and that task running,
     * frames already in flight are still decoded and delivered, because nothing has refused the
     * connection yet.
     *
     * <p>One throw is answered differently, and it is the one this framework raised itself. A
     * listener of an offloaded phase that asks its connection to change phase is refused with
     * {@code AC4012}, thrown out of its own call, and the catalog's promise for that code is that
     * nothing moves and the connection keeps reading. A refusal that the listener did not catch is
     * therefore announced into the pipeline and does not end the connection: a developer who made
     * that mistake gets the diagnostic and a connection that carries on, rather than a connection
     * this framework closed over a call it had already declined to make. Every other failure, this
     * framework's or the listener's own, ends the connection as before.
     *
     * <p>A loop that has stopped running tasks takes neither the failure nor anything else. The
     * close is attempted anyway - the connection is over whatever this class does, because nothing
     * is going to read from it again - and the failure is then rethrown, so that the executor
     * running this task reports it. Rethrowing rather than swallowing is the whole of what keeps a
     * listener's exception from disappearing on this path, and it costs nothing: the task is the
     * last thing this connection had on that thread. The refusal's own type is deliberately not
     * named in that {@code catch} - this class is on the lookup path, whose rule bans a dependency
     * on {@code java.util.concurrent}, and that is the package Netty's refusal lives in.
     *
     * <p>A packet that waited for a connection that has ended in the meantime is skipped: the
     * listener is not called for it, unless the phase it arrived in declared
     * {@linkplain de.splatgames.aether.connex.api.protocol.PhaseAttributes#deliversAfterClose()
     * delivery after close}. Ended means the backlog was {@linkplain OrderedOffloadDispatcher.Backlog#end()
     * ended} - by the application's close, by {@link #end}, or by the channel going inactive - or
     * that the channel is no longer open, which covers the time between a close and the event that
     * reports it. A packet that is not delivered after close is no longer there by then: ending the
     * backlog emptied the place it waited in, so that it does not stay in memory for as long as this
     * thread takes to get here.
     *
     * <p>The place and the bytes this packet took on this connection's backlog are given back in a
     * {@code finally}, so a listener that threw gives them back exactly as one that returned does,
     * and a skipped packet gives them back too.
     *
     * @param ctx      the context of the connection the packet arrived on, used only to get back
     *                 onto its event loop and never handed outside the framework
     * @param packet   the packet the codec produced, decoded on the event loop before the handover,
     *                 or {@code null} if the connection ended while it waited and the phase did not
     *                 declare delivery after close
     * @param listener the listener the phase this packet arrived in dispatches to
     * @param frameBytes        the bytes the packet took on the backlog
     * @param deliverAfterClose whether the packet is delivered after the connection ended
     * @param pausedReads       whether handing this packet over stopped the connection from reading,
     *                          in which case the resume is queued on the event loop once the listener
     *                          returned or the packet was skipped
     */
    private void deliverOffLoop(final @NotNull ChannelHandlerContext ctx,
                                final @Nullable Packet<?> packet,
                                final @NotNull PacketListener listener,
                                final int frameBytes,
                                final boolean deliverAfterClose,
                                final boolean pausedReads) {
        final OrderedOffloadDispatcher.Backlog connectionBacklog = this.backlog;
        try {
            if (packet != null && (deliverAfterClose || !hasEnded(ctx, connectionBacklog))) {
                this.listenerCalls.entered();
                try {
                    deliver(packet, listener);
                } finally {
                    this.listenerCalls.left();
                }
            }
        } catch (final Throwable failure) {
            reportOffLoopFailure(ctx, failure);
        } finally {
            if (connectionBacklog != null) {
                connectionBacklog.release();
                connectionBacklog.releaseBytes(frameBytes);
            }
            if (pausedReads) {
                // Queued behind whatever the listener queued before it returned - a deferred
                // handover among it - and behind the end a failure above queued, which the resume
                // reads through the refused flag rather than turning reading back on.
                this.readPause.resumeLater(ctx, () -> afterListener(ctx));
            }
        }
    }

    /**
     * One packet on its way to the offload thread: the task that thread runs, and the place the
     * packet waits in until then.
     *
     * <p>It is one object for both, which is what the handover costs the reading thread beside the
     * node the executor's queue puts it in. Being the place is what lets the backlog empty it when
     * the connection ends, see {@link OrderedOffloadDispatcher.Backlog#end()}.
     */
    private final class OffloadedPacket extends OrderedOffloadDispatcher.Backlog.Waiting<Packet<?>> {

        private final ChannelHandlerContext ctx;

        private final PacketListener listener;

        private final int frameBytes;

        private final boolean pausedReads;

        private OffloadedPacket(final @NotNull ChannelHandlerContext ctx,
                                final @NotNull Packet<?> packet,
                                final @NotNull PacketListener listener,
                                final int frameBytes,
                                final boolean deliverAfterClose,
                                final boolean pausedReads) {
            super(packet, deliverAfterClose);
            this.ctx = ctx;
            this.listener = listener;
            this.frameBytes = frameBytes;
            this.pausedReads = pausedReads;
        }

        @Override
        protected void skipped() {
            // What the task of this packet gives back when it finds the packet gone.
            final OrderedOffloadDispatcher.Backlog connectionBacklog = PacketDispatcher.this.backlog;
            if (connectionBacklog != null) {
                connectionBacklog.release();
                connectionBacklog.releaseBytes(this.frameBytes);
            }
            if (this.pausedReads) {
                PacketDispatcher.this.readPause.resumeLater(this.ctx, () -> afterListener(this.ctx));
            }
        }

        @Override
        public void run() {
            // A dispatcher that hands over has a backlog, see the constructor.
            final OrderedOffloadDispatcher.Backlog connectionBacklog =
                    Objects.requireNonNull(PacketDispatcher.this.backlog, "backlog");
            final Packet<?> packet = connectionBacklog.take(this);
            if (packet != null && this.pausedReads) {
                // Queued before the listener is called: what the event loop runs ahead of this task
                // was queued before the listener was entered, and what the listener queues comes
                // behind it.
                try {
                    this.ctx.executor().execute(() -> connectionBacklog.theListenerWasEntered(this));
                } catch (final RuntimeException theLoopIsGone) {
                    // Nothing runs on it any more, a handover included.
                }
            }
            deliverOffLoop(this.ctx, packet, this.listener, this.frameBytes,
                    isKeptAfterTheEnd(), this.pausedReads);
        }
    }

    /**
     * Answers, on the offload thread, whether the connection a waiting packet belongs to has ended.
     *
     * @param ctx               the context of the connection
     * @param connectionBacklog the connection's backlog, or {@code null} for a dispatcher without one
     * @return {@code true} if the backlog was ended or the channel is no longer open
     */
    private static boolean hasEnded(final @NotNull ChannelHandlerContext ctx,
                                    final OrderedOffloadDispatcher.@Nullable Backlog connectionBacklog) {
        return (connectionBacklog != null && connectionBacklog.hasEnded()) || !ctx.channel().isOpen();
    }

    /**
     * Brings a failure raised on the offload thread back to the event loop that owns the connection.
     *
     * @param ctx     the context of the connection the packet arrived on
     * @param failure what the listener threw, or what this framework refused it with
     */
    private void reportOffLoopFailure(final @NotNull ChannelHandlerContext ctx,
                                      final @NotNull Throwable failure) {
        try {
            if (isAPhaseChangeThisFrameworkDeclined(failure)) {
                ctx.executor().execute(() -> ctx.channel().pipeline().fireExceptionCaught(failure));
                return;
            }
            ctx.executor().execute(() -> end(ctx, failure));
        } catch (final Throwable theLoopIsGone) {
            try {
                ctx.channel().close();
            } catch (final Throwable theChannelIsGoneToo) {
                failure.addSuppressed(theChannelIsGoneToo);
            }
            if (failure instanceof final RuntimeException unchecked) {
                throw unchecked;
            }
            if (failure instanceof final Error fatal) {
                throw fatal;
            }
            throw new IllegalStateException(
                    "A listener of an offloaded phase failed and this connection's event loop had "
                            + "already stopped, so nothing could be told about it there.", failure);
        }
    }

    /**
     * Answers whether a failure is this framework's own refusal of a phase change asked for from an
     * offloaded listener, which is the one failure that must not end the connection.
     *
     * <p>{@code AC4012} is raised at the call the listener made, and what the catalog promises for
     * it is that the connection stays in the phase it was in and keeps reading. A refusal that
     * reaches this class uncaught is a developer who did not catch it, not a connection that has
     * stopped working, and closing over it would make the promise false for every listener that does
     * not wrap its own call.
     *
     * @param failure what the listener threw
     * @return {@code true} if this is the {@code AC4012} refusal and the connection is to carry on
     */
    private static boolean isAPhaseChangeThisFrameworkDeclined(final @NotNull Throwable failure) {
        return failure instanceof final PhaseBoundaryRefusedException refused
                && Diagnostics.PHASE_CHANGE_FROM_AN_OFFLOADED_LISTENER.equals(refused.code());
    }

    /**
     * Refuses a frame whose codec decoded a packet without reading every byte the frame carried.
     *
     * <p>A frame is one packet's whole encoding, and a codec that stops short leaves bytes this
     * dispatcher never interprets - so accepting the packet anyway would give every registered id as
     * many valid wire encodings as there are ways to pad the bytes after it, up to the framing
     * layer's own limit. That is the canonicity a codec's own decode is required to have, lifted to
     * the frame boundary where no single codec's own round-trip test can see it. {@code AC4011} is
     * the code for it.
     *
     * @param codec         the codec that decoded the packet, named in the report so the mismatch can
     *                      be traced back to it
     * @param packetId      the id the frame carried
     * @param buffer        the view the codec read the packet through
     * @param dispatchPhase the phase this frame's dispatch was resolved against, read once before
     *                      {@code codec.decode} ran rather than off this dispatcher's current field -
     *                      a decode that itself moved this connection on must not make this refusal
     *                      name the phase being entered instead of the one this frame arrived in
     * @throws ProtocolViolationException if the buffer still holds bytes after the codec returned
     */
    private void requireFrameFullyConsumed(final @NotNull Codec<? extends Packet<?>> codec,
                                           final int packetId,
                                           final @NotNull PacketBuffer buffer,
                                           final @NotNull PhaseId dispatchPhase) {
        final int trailing = buffer.readableBytes();
        if (trailing > 0) {
            throw new ProtocolViolationException(
                    Diagnostics.PACKET_TRAILING_BYTES_AFTER_BODY,
                    "The codec " + codec + " for packet id " + packetId + " in phase "
                            + dispatchPhase.name() + " left " + trailing
                            + " byte(s) unread at the end of the frame.",
                    dispatchPhase, this.direction, packetId);
        }
    }

    /**
     * Answers a packet the current phase and direction registers nothing under, and never delivers
     * it.
     *
     * <p>The one place {@code AC4010} is reported. The set of answers is closed by the compiler
     * rather than by a default clause: there
     * is deliberately no fourth case that hands the packet on, and adding one would have to be
     * written into the sealed hierarchy one module away before it could be written here.
     *
     * <p>The frame is not read from and not advanced. The id has already been taken off it and
     * whatever follows is left where it lies, because the frame boundary rather than a byte count is
     * what keeps the stream in step.
     *
     * <p>The rejection is announced to the platform's flight recorder before the policy runs, as a
     * {@link de.splatgames.aether.connex.core.internal.jfr.PacketRejectedEvent}, so all three
     * answers are recorded alike: a packet the phase does not register was refused whether the
     * connection then closed, the frame was dropped, or a callback was told about it. Nothing is
     * recorded, and nothing is read to record, unless a recording is running with that event
     * enabled.
     *
     * <p>The line {@link RejectionReporter} writes is produced at the same point and under the same
     * rule: before the policy runs, so that all three answers read alike, and only if something is
     * listening. What it costs when nothing is is nothing at all - see {@link #reportTheRejection}.
     *
     * @param ctx            the context of the connection the packet arrived on
     * @param packetId       the id the peer sent, which is whatever it chose to send
     * @param dispatchPhase  the phase this frame's dispatch was resolved against, read once before
     *                       this method ran rather than off this dispatcher's current field, for the
     *                       same reason {@link #requireFrameFullyConsumed} takes it as a parameter
     * @param dispatchPolicy that phase's policy, resolved at the same time and for the same reason
     */
    private void unexpected(final @NotNull ChannelHandlerContext ctx, final int packetId,
                            final @NotNull PhaseId dispatchPhase,
                            final @NotNull UnexpectedPacketPolicy dispatchPolicy) {
        recordTheRejection(ctx, packetId, dispatchPhase);
        reportTheRejection(packetId, dispatchPhase, dispatchPolicy);
        switch (dispatchPolicy) {
            case UnexpectedPacketPolicy.Close ignored -> end(ctx, new ProtocolViolationException(
                    Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE,
                    "Packet id " + packetId + " is not registered in this phase and direction, and "
                            + "this phase closes on a packet it does not expect.",
                    dispatchPhase, this.direction, packetId));
            case UnexpectedPacketPolicy.Drop ignored -> {
                // The whole frame is discarded by the caller's release. Nothing else is owed: the
                // policy carries no obligation to advance a reader past anything.
            }
            case UnexpectedPacketPolicy.Custom custom ->
                    custom.handle(new PacketContext(dispatchPhase, this.direction, packetId));
        }
    }

    /**
     * Records the rejection to the platform's flight recorder, or does nothing at all.
     *
     * <p>The check comes before anything is read for the event, because a phase whose policy is the
     * dropping one answers an unexpected packet without ending the connection - so this is a path a
     * peer can drive as fast as it can write frames, and a peer must not be able to make this
     * handler do work nobody asked to record.
     *
     * <p>The identity written on the event is the channel's rather than the peer's address, because
     * it is the one value {@code PhaseSwitch} can put on
     * {@link de.splatgames.aether.connex.core.internal.jfr.PhaseChangedEvent} as well, and two
     * events that name a connection differently cannot be read together.
     *
     * @param ctx           the context of the connection the packet arrived on, read for the
     *                      channel's identity and nothing else
     * @param packetId      the id the peer sent
     * @param dispatchPhase the phase this frame's dispatch was resolved against
     */
    private void recordTheRejection(final @NotNull ChannelHandlerContext ctx, final int packetId,
                                    final @NotNull PhaseId dispatchPhase) {
        if (!PacketRejectedEvent.isRecording()) {
            return;
        }
        final PacketRejectedEvent event = new PacketRejectedEvent();
        event.connection = ctx.channel().id().asLongText();
        event.phase = dispatchPhase.name();
        event.direction = this.direction.name();
        event.packetId = packetId;
        event.commit();
    }

    /**
     * Writes the one line that says why this packet did not arrive, or does nothing at all.
     *
     * <p>Three questions, in this order and for three different reasons. The per-connection budget
     * is asked first because it is an {@code int} against a field and because a connection that has
     * spent its allowance is not to consult a logger per frame for the rest of its life. The level is
     * asked second, through {@link RejectionReporter#isReporting()}, because the facade's own
     * placeholder form would have evaluated and gathered the arguments before looking at the level -
     * so asking here is the whole of what makes a disabled level cost nothing. The process-wide
     * budget is asked last, through {@link RejectionReporter#acquireProcessWideBudget()}, because it
     * is the one question that coordinates across every connection's thread and is worth paying only
     * once the cheaper two have already agreed a line is wanted; it exists because this field is one
     * dispatcher's own count and a peer that closes and reconnects gets a fresh dispatcher and a
     * fresh count, so nothing about this field alone bounds how many lines a reconnecting peer costs
     * an operator's disk.
     *
     * <p>A refusal that is not handed to {@link RejectionReporter#report} spends nothing, which is
     * why the per-connection budget is decremented only once every question above has answered yes,
     * rather than above them: a deployment that turns the level up in the middle of a long-lived
     * connection gets the whole allowance rather than the remainder of one that was being spent while
     * nobody was listening, and a connection throttled by the process-wide budget keeps the rest of
     * its own allowance for later rather than losing it to a line nobody had room to write.
     *
     * @param packetId       the id the peer sent
     * @param dispatchPhase  the phase this frame's dispatch was resolved against
     * @param dispatchPolicy that phase's policy, resolved at the same time
     */
    private void reportTheRejection(final int packetId, final @NotNull PhaseId dispatchPhase,
                                    final @NotNull UnexpectedPacketPolicy dispatchPolicy) {
        if (this.rejectionReportsLeft == 0 || !RejectionReporter.isReporting()) {
            return;
        }
        if (!RejectionReporter.acquireProcessWideBudget()) {
            return;
        }
        this.rejectionReportsLeft--;
        RejectionReporter.report(this.protocol, packetId, dispatchPhase, this.direction, dispatchPolicy,
                this.rejectionReportsLeft == 0);
    }

    /**
     * Hands a decoded packet to the listener by letting the packet call its own method on it.
     *
     * <p>The framework's one unchecked cast, concentrated here on purpose so that it sits in one
     * place instead of in every implementation of
     * {@link de.splatgames.aether.connex.api.packet.Packet#handle}. A packet registered against a
     * listener interface it does not dispatch to would make this a {@link ClassCastException} raised
     * from a synthetic bridge method, which is why
     * {@link de.splatgames.aether.connex.api.registry.PacketRegistry#build()} refuses that pairing
     * when the protocol is built and this method may assume it has not.
     *
     * @param packet   the packet the codec produced
     * @param listener the listener the phase this connection is in dispatches to
     */
    @SuppressWarnings("unchecked")
    private static void deliver(final @NotNull Packet<?> packet, final @NotNull PacketListener listener) {
        ((Packet<PacketListener>) packet).handle(listener);
    }

    /**
     * Ends the connection on something it cannot carry on from.
     *
     * <p>Three things happen, in this order and for this reason: the dispatcher records that it has
     * given up, so that every frame arriving while the close is in flight is discarded rather than
     * decoded; reading stops, so the connection asks for no more; and only then is the failure
     * announced, because announcing it is what may rearrange the pipeline.
     *
     * <p>Only the first failure gets that far. A connection already ended returns here doing
     * nothing, so one bad packet is one exception in the pipeline: the guard in {@code channelRead}
     * keeps a later frame from being decoded at all, and this one keeps a second failure arriving
     * from an offload thread behind the first from being reported again against a connection that is
     * already closing.
     *
     * <p>A dispatcher that has already been taken out of the pipeline closes nothing and stops no
     * reads. That channel belongs to the application again, which is what
     * {@link de.splatgames.aether.connex.ConnexChannel#uninstall} promises it, and the only packet
     * that can reach this method afterwards is one that was already on the offload thread when the
     * uninstall ran. Its failure is announced from the head of the channel's own pipeline instead, so
     * the application hears that its listener threw without this framework taking the channel back
     * to close it.
     *
     * <p>The failure is reported as itself rather than wrapped, so a handler catching this
     * framework's peer-misbehaved family by type catches a violation raised below this class exactly
     * as it catches {@code AC4010}, and a defect in a listener arrives as the defect it is.
     *
     * @param ctx   the context of the connection to close
     * @param cause what went wrong, whether the peer's doing or a listener's
     */
    private void end(final @NotNull ChannelHandlerContext ctx, final @NotNull Throwable cause) {
        if (this.refused) {
            return;
        }
        this.refused = true;
        if (ctx.isRemoved()) {
            ctx.channel().pipeline().fireExceptionCaught(cause);
            return;
        }
        endBacklog();
        releaseHeldFrames();
        ctx.channel().config().setAutoRead(false);
        announce(ctx, cause);
        ctx.close();
    }

    /**
     * Passes a failure on to the handlers behind this one, the way any failure travels a pipeline.
     *
     * <p>A {@link ProtocolViolationException}, raised here or by any handler ahead of this one, is
     * reported here as one line by {@link ViolationReporter} instead when this dispatcher is the last
     * handler of the pipeline: nothing behind it would take the violation, and Netty's tail of the
     * pipeline would log it as an exception nobody handled, with its whole stack trace, which reads
     * like a bug where a peer only sent something the protocol does not allow. A handler the
     * application installed behind this one is handed every failure, a violation as well, and decides
     * what to do with it. Every other failure is passed on as before.
     *
     * <p>An {@link EmbeddedChannel} is the exception: its tail logs nothing and keeps the failure for
     * {@link EmbeddedChannel#checkException()}, which is how a test reads it, so a violation is passed
     * on to it as before.
     *
     * @param ctx   the context of this dispatcher's own connection
     * @param cause what went wrong
     */
    @Override
    public void exceptionCaught(final @NotNull ChannelHandlerContext ctx, final @NotNull Throwable cause) {
        announce(ctx, cause);
    }

    /**
     * Passes a failure on to the next handler, or reports a violation as one line where no next
     * handler of the application's own exists.
     *
     * @param ctx   the context of this dispatcher's own connection
     * @param cause what went wrong
     */
    private void announce(final @NotNull ChannelHandlerContext ctx, final @NotNull Throwable cause) {
        if (cause instanceof final ProtocolViolationException violation && ctx.pipeline().last() == this
                && !(ctx.channel() instanceof EmbeddedChannel)) {
            ViolationReporter.report(ctx.channel().remoteAddress(), this.phase, violation);
            return;
        }
        ctx.fireExceptionCaught(cause);
    }

    /**
     * Refuses a table that was not frozen from this protocol.
     *
     * <p>A table assigns its phase indexes from the protocol's own phase order, so the two agree
     * position by position or they are not a pair. Checked once, here, because every lookup
     * afterwards trusts that an index means the same phase in both.
     *
     * @param table    the table to check
     * @param protocol the definition it is supposed to have been frozen from
     * @throws IllegalArgumentException if the two do not declare the same phases in the same order
     */
    private static void requireTableOf(final @NotNull ProtocolTable table, final @NotNull Protocol protocol) {
        final List<PhaseId> declared = protocol.phases();
        if (declared.size() != table.phaseCount()) {
            throw new IllegalArgumentException(
                    "This table holds " + table.phaseCount() + " phases and the protocol declares "
                            + declared.size() + ", so it was frozen from some other definition.");
        }
        for (int index = 0; index < declared.size(); index++) {
            if (!table.phase(index).equals(declared.get(index))) {
                throw new IllegalArgumentException(
                        "This table addresses phase " + index + " as \"" + table.phase(index).name()
                                + "\" and the protocol declares \"" + declared.get(index).name()
                                + "\" there, so it was frozen from some other definition.");
            }
        }
    }
}
