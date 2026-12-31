package de.splatgames.aether.connex;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.diagnostic.Describable;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.core.internal.PrologueRecord;
import de.splatgames.aether.connex.core.internal.StartupChecks;
import de.splatgames.aether.connex.core.internal.BlockedLoopDetector;
import de.splatgames.aether.connex.core.internal.CumulationCheck;
import de.splatgames.aether.connex.core.internal.EncryptionGate;
import de.splatgames.aether.connex.core.internal.FrameDecoder;
import de.splatgames.aether.connex.core.internal.FrameEncoder;
import de.splatgames.aether.connex.core.internal.OrderedOffloadDispatcher;
import de.splatgames.aether.connex.core.internal.PacketDispatcher;
import de.splatgames.aether.connex.core.internal.PacketEncoder;
import de.splatgames.aether.connex.core.internal.ProtocolTable;
import de.splatgames.aether.connex.core.internal.ProtocolTables;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelOutboundBuffer;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.EventLoop;
import io.netty.channel.socket.ChannelInputShutdownEvent;
import io.netty.channel.socket.DuplexChannel;
import io.netty.handler.ssl.SslHandler;
import io.netty.util.ReferenceCountUtil;
import io.netty.util.AttributeKey;
import io.netty.util.NettyRuntime;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import io.netty.util.concurrent.ImmediateEventExecutor;
import io.netty.util.concurrent.ScheduledFuture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.net.SocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Puts a protocol into a Netty channel this framework did not create, and takes it out again.
 *
 * <p>This is the escape hatch that decides whether the facade is a facade or a cage. An application
 * that already owns its bootstrap, its event loop group and its own handlers keeps all three: it
 * hands a channel over, gets a {@link Connection} back, and the framework's three handlers take
 * their places in the pipeline beside whatever was already there. Nothing here creates a channel,
 * binds a port or opens a socket, and nothing here needs the application to have used this
 * framework's own server.
 *
 * <h2>One of these per protocol, not per connection</h2>
 *
 * <p>{@link #forProtocol(Protocol, PacketDirection, int)} freezes the protocol into the table every
 * connection reads through, which is the expensive half of setting a connection up and the half
 * that does not depend on the channel. Build one instance where the protocol is built and install
 * from it as often as connections arrive; building one per connection freezes one table per
 * connection and wastes both the work and the memory.
 *
 * <p>An instance is immutable and holds nothing belonging to any one connection, so it is safe to
 * share across threads and across event loops. {@link #install(Channel, ListenerFactory)} is what
 * builds the per-connection state, and it builds a fresh set every time.
 *
 * <h2>Where the handlers go</h2>
 *
 * <p>The three handlers are appended to the pipeline in the order
 * {@link PipelineSlots#FRAME_DECODER}, {@link PipelineSlots#FRAME_ENCODER},
 * {@link PipelineSlots#PACKET_DISPATCHER}, at the tail of whatever is already there. Appending
 * rather than inserting is what keeps an application's own handlers where it put them: a TLS
 * handler, a traffic shaper or a logger installed before this call stays nearer the head and still
 * sees every byte, in both directions, exactly as it did before. A handler installed afterwards may
 * go anywhere the application likes, and
 * {@code addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, handler)} is the
 * position {@link PipelineSlots#USER_HANDLER} documents: whole frames in, framed writes out.
 *
 * <h2>Every call here belongs on the channel's own event loop</h2>
 *
 * <p>{@link #install(Channel, ListenerFactory)}, {@link #uninstall(Channel)} and
 * {@link #refusePlaintextPiggyBackedOnAHandover(Channel)} refuse a call made from any other thread
 * with an {@link IllegalStateException}, and refuse a channel that is registered with no event loop
 * at all - one that has not been registered yet, or one that has closed and been deregistered again.
 * The first two build or discard per-connection state whose fields are plain and uncoordinated by
 * design, and both edit a pipeline that another thread may be reading from at the same moment; the
 * third reads what the framing layer has cumulated, which belongs to that loop and to nothing else.
 * A {@link io.netty.channel.ChannelInitializer} is already on the right
 * thread, and anything else reaches it with {@code channel.eventLoop().execute(...)}.
 *
 * <h2>The seam an encryption handover calls</h2>
 *
 * <p>{@link #refusePlaintextPiggyBackedOnAHandover(Channel)} is not part of installing or
 * uninstalling anything, and an application that never encrypts a connection never calls it. It is
 * here because the check it makes reads this framework's own framing layer, which nothing outside
 * this module may reach, and it is asked at an instant only whatever performed the handover knows:
 * the one at which encryption has just been switched on for a connection that was speaking in the
 * clear a moment earlier. That method's own documentation says what it refuses and why the timing is
 * the whole of it.
 *
 * <p>A call made after the read that carried the handover's own packet depends on the phase. In a
 * plaintext phase with a declared transition into an encrypted phase, a call made by the listener of
 * the switch packet, or queued by it before it returns with {@code execute}, {@code submit} or
 * {@code lazyExecute} on the event loop, or in a future
 * listener notified on the event loop by then, finds every frame the peer sent behind that packet
 * held back and undelivered, and refuses them. The phase that counts is the one the connection is in
 * when the listener of the switch packet has returned: the phase that packet arrived in, or one its
 * listener entered before it returned. A call made from a task within the pause of its packet also
 * reads how many frames came out of the read that carried the switch packet: one is a peer that
 * sent the packet the handover is bound to and nothing else, more than one is a peer that coalesced,
 * and the connection is refused with the same code. A call made later - from a callback, a task
 * queued with {@code schedule} or {@code executeAfterEventLoopIteration}, another thread or a future
 * listener notified afterwards - and a call a task makes in a plaintext phase without that
 * transition are bound to no packet and refused with the same code, whatever the peer sent.
 *
 * <h2>Uninstalling, and the frame that was half-way through</h2>
 *
 * <p>{@link #uninstall(Channel)} removes exactly the three handlers this class installed and leaves
 * every other handler at its own name, in its own position, as the same instance. It does not close
 * the channel: handing the channel back intact is the whole point.
 *
 * <p>It belongs on a frame boundary. Netty's own {@link io.netty.handler.codec.ByteToMessageDecoder}
 * sends whatever bytes it was holding downstream as one raw read the moment it is removed, so
 * uninstalling while a frame is half-arrived puts those bytes - length prefix and all - into the
 * pipeline as one unframed message. The three handlers are removed from the tail towards the head so
 * that the message travels past nothing of this framework's: a dispatcher still in place would read
 * that length prefix as a packet id and close the connection over it. What it does reach is whatever
 * the application installed behind the framework's own handlers, or, if it installed nothing there,
 * the pipeline's tail, where Netty releases it. Neither is an argument for uninstalling mid-frame;
 * it is what happens when something else already decided the moment.
 *
 * <p>A plaintext phase with a declared transition into an encrypted phase holds back further frames
 * while a listener's queued tasks are pending: in an offloaded phase while one of its packets is with
 * its listener, and on the event loop after a packet whose listener queued a task. An uninstall
 * made while frames are held
 * back - one queued on the event loop by a listener, or one made by the listener of a packet that
 * was itself held back - passes them on ahead of the decoder's leftover bytes, as one raw read with
 * each length prefix written back in front of its frame, so the next handler sees the bytes the peer
 * wrote, in the order it wrote them - unless a handler of the application's own in
 * {@link PipelineSlots#USER_HANDLER} changed the frames on their way to the dispatcher, in which case
 * the held frames are passed on as that handler left them and only the decoder's leftover bytes are
 * raw. Reading, which such a phase turns off while it holds frames back, is turned back on.
 *
 * <p>An uninstall is not a way to start TLS. Bytes still held when it runs arrived in the clear, and
 * a handler reading TLS records that the application put in front of the framing layer beforehand
 * must not have them handed to the handlers behind it as though they had come through it. An
 * uninstall that finds such a handler - Netty's {@code SslHandler}, {@code SniHandler} or
 * {@code OptionalSslHandler} - ahead of the framing layer while frames are held back or bytes are
 * waiting in the frame decoder asks whether this connection reads through TLS. It does if a handover
 * through {@link #refusePlaintextPiggyBackedOnAHandover(Channel)} put the handler there, or if one of
 * those three handlers was there at the install and the first bytes the framing layer read reached it
 * behind an {@code SslHandler} or a {@code SniHandler}. An {@code OptionalSslHandler} at the install
 * therefore counts for a peer that started TLS, and not for a peer that went on in the clear, for
 * which it left the pipeline again. If the connection does not read through TLS, the uninstall
 * discards both, takes the framework's handlers
 * out as usual, and then refuses the connection with {@code AC3006}: it is reported into the
 * pipeline, the channel is closed and the violation is thrown. A TLS handler added after the
 * uninstall is out of this framework's sight, and so is a TLS handler of the application's own that
 * is none of those three: the bytes passed on reach them in the clear. Start TLS with a handover
 * instead.
 *
 * <p>The {@link Connection} handed out by the matching install stops sending once the channel has
 * been uninstalled. A payload written after the frame encoder has gone would reach the wire with no
 * length prefix on it and desynchronise the peer for good, so such a send is discarded exactly as a
 * send after {@link Connection#close()} is.
 *
 * <h2>Where an offloaded phase's packets are handled, and who owns the threads</h2>
 *
 * <p>A protocol declaring at least one phase with {@link DispatchMode#ORDERED_OFFLOAD} gets one
 * pool of threads per instance of this class, built by
 * {@link #forProtocol(Protocol, PacketDirection, int)} beside the frozen table and for the same
 * reason: it is the expensive half of setting a connection up and it does not depend on the channel.
 * A protocol that declares no such phase builds no pool at all, so an application that never asked
 * to be offloaded never pays for the machinery. The pool is sized at twice the processors this
 * runtime reports, which is what {@link #install(Channel, ListenerFactory)} spreads connections
 * across (the client {@link Connex#client} opens builds its own instance for its one connection,
 * with a pool of one thread); its threads start on the first packet actually handed to one and not before, so building
 * an instance of this class costs no thread even when the protocol declares an offloaded phase.
 *
 * <p>Each install takes one thread out of that pool and the connection keeps it for its whole life,
 * across every phase change it makes. That is where the ordering comes from: one connection's
 * packets are handled one at a time in the order they arrived, while other connections are handled
 * at the same time on the other threads of the pool. Which thread a channel was given is remembered
 * on the channel together with the instance that gave it, so this instance installing into the same
 * channel again reuses it for as long as this instance's pool has not since been asked to stop - a
 * reinstall that finds it has is handed no thread at all instead, the same as a fresh channel would
 * be, rather than a reference into a pool whose thread may already have terminated. An install by
 * another instance - which owns another pool - chooses out of its own regardless.
 *
 * <p>An install that arrives once {@link #shutdownOffloadedDelivery()} has been asked for is not
 * refused: a connection accepted while another thread is closing the server reaches this class
 * through the same install every other connection does, and a refusal there would end a connection
 * over a call the application never made. Once that call has taken effect - which is not always the
 * same instant it was made; {@link OrderedOffloadDispatcher}'s own documentation, under "Asking for
 * a thread while the pool is being stopped", says what the narrow window between the two leaves open
 * - this call takes no thread out of the pool and is handled on its own event loop instead. What it
 * costs is that this one connection's offloaded listeners run on the loop, so they block it the way
 * any other handler on it would.
 *
 * <p>A listener of an offloaded phase may not move its connection into another phase where it
 * stands. {@link Connection#enterPhase(PhaseId)} refuses a call made from a connection's own offload
 * thread with {@code AC4012}, thrown there rather than obeyed, because the loop does not wait for
 * such a listener and has already decided which phase the frames behind its packet are read against.
 * That refusal is what makes reading on safe, and reading on is what the mode is for. A refusal the
 * listener does not catch is announced into the connection's pipeline and closes nothing, which is
 * what that code's own documentation promises.
 *
 * <p>What such a listener calls instead is {@link Connection#requestPhase(PhaseId)}, which hands the
 * move to this connection's event loop. Without it an offloaded phase would be a phase with no
 * supported way out - the move has to be made by something on the loop, and while the connection is
 * in an offloaded phase every packet of it goes to the offload thread instead. What it gives up is
 * the position in the stream: packets that arrive before the loop reaches the move are read against
 * the phase being left, and packets of the phase being entered are handled on the loop while
 * packets of the phase being left may still be queued on the offload thread. Ordering is per
 * connection within one dispatch mode, and a move between modes is where the two orders part.
 *
 * <p>A peer cannot outrun such a listener without limit. Packets handed over and not yet handled are
 * counted per connection, and a connection past
 * {@code OrderedOffloadDispatcher.MAX_PENDING_PACKETS_PER_CONNECTION} of them is ended with
 * {@code AC4013} rather than queueing another. The count is the connection's own, so a connection
 * sharing a thread with one whose listener has stopped draining is not affected by its arrears.
 *
 * <p>{@link #shutdownOffloadedDelivery()} is what ends the pool, and it is not optional once
 * offloaded delivery has actually happened: those threads are deliberately not daemon threads -
 * work handed to a connection is real work - so a JVM whose application has finished does not exit
 * until that call has completed. An instance whose protocol declares no offloaded phase, and one
 * whose offloaded phases never carried a packet, hold nothing open and need no call.
 *
 * <p>What a connection ending does to work already handed over: nothing. The thread it was sharing
 * serves other connections too, so a close cannot cancel what is queued on it, and packets handed
 * over before the channel closed are handled after it closed - possibly after a
 * {@link Connection.CloseListener} has already run. A listener answering one of them finds a
 * connection that discards what it sends and refuses to move, which is what
 * {@link Connection#send(Packet)} already promises for a send after close. A listener that has to
 * know reads {@link Connection#phase()} or registers a close listener; it may not assume the
 * connection is still open because a packet of its own arrived.
 *
 * <h2>Describing a connection</h2>
 *
 * <p>{@link #describe(Connection)} writes out what a connection is doing - the phase it is in, and
 * the security level and dispatch mode that phase was declared with - the way
 * {@link de.splatgames.aether.connex.api.registry.Protocol#describe()} writes out what a definition
 * declares. It is a static method here rather than a method on {@link Connection} because a
 * connection handle may not reach the package
 * {@link de.splatgames.aether.connex.api.diagnostic.Describable} lives in, and it takes the
 * connection rather than the channel because that is what a packet listener is holding when it wants
 * to say what is going on.
 *
 * <h2>Thread safety</h2>
 *
 * <p>An instance of this class is immutable and safe to share. The {@link Connection} it hands back
 * is safe to use from any thread, which is that interface's own promise. The three methods that take
 * a {@link Channel} are the exception and are documented as such above: they belong on that
 * channel's event loop. {@link #shutdownOffloadedDelivery()} belongs to no loop and may be called
 * from anywhere, including from a shutdown hook - what may not be done from anywhere is waiting on
 * what it returns. A listener of an offloaded phase runs on one of the threads that future is
 * waiting for, so waiting there is waiting for itself: the timed form returns {@code false} having
 * achieved nothing and the untimed one never returns. Such a listener may ask for the shutdown and
 * must leave the waiting to whoever is stopping the application.
 *
 * {@snippet lang=java :
 * // Built once, beside the protocol, and shared by every connection that speaks it.
 * Protocol protocol = registry.build();
 * ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, 64 * 1024);
 *
 * // An ordinary Netty server this framework knows nothing about.
 * new ServerBootstrap()
 *         .group(bossGroup, workerGroup)
 *         .channel(NioServerSocketChannel.class)
 *         .childHandler(new ChannelInitializer<SocketChannel>() {
 *             @Override
 *             protected void initChannel(SocketChannel child) {
 *                 // The application's own handler, installed first and left where it is.
 *                 child.pipeline().addLast(PipelineSlots.userSlot("audit"), new AuditHandler());
 *
 *                 Connection connection = connex.install(child, (phase, established) ->
 *                         new LoginHandler(established));
 *                 connection.onClose(closed -> sessions.release(closed));
 *             }
 *         })
 *         .bind(25565);
 *
 * // Later, on that channel's own event loop: the framework steps out and the channel is the
 * // application's again, with every handler it installed itself untouched.
 * connex.uninstall(child);
 *
 * // When the application stops, and only needed if a phase declared ORDERED_OFFLOAD: the threads
 * // that handled it are not daemon threads, so this is what lets the JVM exit. Waited on from the
 * // thread stopping the application - never from a listener of an offloaded phase, which is one of
 * // the threads being waited for.
 * connex.shutdownOffloadedDelivery().await(5, TimeUnit.SECONDS);
 * }
 *
 * @author Erik Pförtner
 * @see PipelineSlots
 * @see de.splatgames.aether.connex.api.connection.Connection
 * @since 0.1.0
 */
public final class ConnexChannel {

    /**
     * Where a channel's installation is remembered, so that a second install is refused and an
     * uninstall knows which connection it is ending.
     *
     * <p>An attribute rather than a lookup through the pipeline: the pipeline says which handlers
     * are present and not which {@link Connection} they were built alongside, and the connection is
     * what has to stop sending when the encoder is taken away.
     */
    private static final AttributeKey<InstalledConnection> INSTALLED =
            AttributeKey.valueOf(ConnexChannel.class, "installed");

    /**
     * Where the thread a channel's offloaded work is handled on is remembered, together with the
     * instance of this class whose pool that thread came out of.
     *
     * <p>The pair is what makes the memoisation safe rather than the executor alone. A channel can
     * be installed into by one instance, uninstalled, and installed into by another - two instances
     * over one protocol is an ordinary shape, and nothing forbids it - and the two own different
     * pools. An executor remembered without its owner would then be handed to the second instance's
     * connection: shutting the first instance down would end the second's connections, and shutting
     * the second down would drain nothing while the first instance's threads kept the JVM alive.
     * Reading the owner back is what turns that into a fresh choice out of the right pool.
     *
     * <p>It is written only where an install has succeeded. An install that refuses leaves the
     * channel exactly as it was found, and a thread chosen for a connection that was never built is
     * part of that.
     */

    private static final AttributeKey<PinnedOffloadThread> OFFLOAD_THREAD =
            AttributeKey.valueOf(ConnexChannel.class, "offload-thread");

    /**
     * Where a connection's prologue record is kept, so that the digest can be read back from a
     * {@link Connection} without the two framing handlers having to be found again.
     */
    private static final AttributeKey<PrologueRecord> PROLOGUE =
            AttributeKey.valueOf(ConnexChannel.class, "prologue");

    /**
     * Any Unicode line-break sequence, which a line of a description or of a log line may not carry.
     *
     * <p>The peer's address is the one part of a connection's description that is made outside this
     * process, by whatever {@link io.netty.channel.Channel} implementation the application handed
     * over, and {@link Describable.Description} refuses a part carrying a line terminator. A
     * diagnostic that throws while somebody is diagnosing is worse than one that flattens an odd
     * address onto the line it belongs on, so this is what flattens it.
     *
     * <p>This is deliberately the same pattern {@link Describable.Description} refuses a part for
     * carrying: the two have to agree, because widening one without the other would either start
     * throwing out of a call this class already flattened for, or stop flattening something
     * {@link Describable.Description} still refuses.
     */
    private static final Pattern LINE_TERMINATOR = Pattern.compile("\\R");

    /**
     * The longest a peer's address is allowed to render as, in characters, before it is truncated.
     *
     * <p>The peer's address is made outside this process - for TCP it is chosen by the operating
     * system, but for a Netty domain-socket channel the accepted peer picks its own abstract-namespace
     * name, so it is not TCP-only trusted input. Flattening its line breaks is not enough on its own:
     * an address of a couple of hundred characters is still a diagnostic line nobody can read past,
     * and log consumers that truncate a line rather than wrapping it would cut the rest of the
     * description off with it.
     */
    private static final int MAX_PEER_ADDRESS_LENGTH = 200;

    /**
     * What a truncated peer address ends with, so a reader knows the line was cut rather than that
     * the address genuinely ended there.
     */
    private static final String PEER_ADDRESS_TRUNCATED_SUFFIX = "...(truncated)";

    /**
     * How many threads the pool for a protocol's offloaded phases runs: twice the processors this
     * runtime reports, and at least one.
     *
     * <p>A count rather than a parameter, because {@link #forProtocol(Protocol, PacketDirection,
     * int)} is what every caller reaches this class through and a number nobody can name a better
     * value for is not worth a parameter on it. Twice the processors is the shape Netty sizes a
     * group of its own with, and it is the right shape here for the same reason it is there: threads
     * are what connections are spread across, a connection pinned to one of them is handled by it
     * alone, and a phase declares offloading precisely because its handlers wait for something -
     * time during which that thread is doing nothing a processor would otherwise be doing.
     *
     * <p>{@link NettyRuntime#availableProcessors()} rather than the platform's own count, because it
     * is the number the transport underneath has already been sized against and it can be told what
     * a container actually granted.
     */
    private static final int OFFLOAD_THREADS = Math.max(1, NettyRuntime.availableProcessors() * 2);

    /**
     * How many bytes may wait to be written to one connection's peer, when the application names no
     * number of its own: four mebibytes.
     *
     * <p>Bytes wait when the peer reads more slowly than its connection is written to, or not at all.
     * Past the limit the connection is closed with
     * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics#PENDING_WRITES_ABOVE_LIMIT
     * AC4014} instead of keeping every further packet in memory for a peer that does not take it.
     * Four mebibytes is twice the largest frame the wire format can carry, so one packet of any size
     * never reaches it on its own, and it is small enough that a server with thousands of
     * connections can afford it for each of them. An application that writes in bursts larger than
     * that, or that serves more connections than it can afford four mebibytes for, names its own
     * number through {@link #forProtocol(Protocol, PacketDirection, int, long)} or the
     * {@link Connex} overloads that take one.
     *
     * @since 0.1.1
     */
    public static final long DEFAULT_MAX_PENDING_WRITE_BYTES = 4L * 1024 * 1024;

    /**
     * The definition every connection installed from here speaks, held because it is where a phase's
     * policy and the phase a connection starts in both live.
     */
    private final Protocol protocol;

    /**
     * The frozen table, built once here and shared by every connection this instance installs.
     */
    private final ProtocolTable table;

    /**
     * The direction connections installed from here read, which is a role of this end of the
     * conversation rather than anything a packet carries.
     */
    private final PacketDirection reads;

    /**
     * The direction connections installed from here write, which is the other one.
     */
    private final PacketDirection writes;

    /**
     * The largest frame either half of the framing layer will accept or produce, in bytes.
     */
    private final int maxFrameLength;

    /**
     * How many bytes may wait to be written to a connection installed from here before it is closed
     * with {@code AC4014}.
     */
    private final long maxPendingWriteBytes;

    /**
     * The pool the offloaded phases of this protocol are handled on, or {@code null} because this
     * protocol declares none.
     *
     * <p>Built here rather than per connection, the same way {@link #table} is: a pool is what
     * connections are spread across, and one per connection would be one thread per connection,
     * which is the arrangement offloading exists to avoid. {@code null} rather than an empty pool
     * for a protocol with no offloaded phase, so that nothing is created for an application that
     * never asked for it and every dispatcher such a protocol builds is handed no executor at all.
     */
    private final @Nullable OrderedOffloadDispatcher offload;

    /**
     * Freezes the protocol and remembers what every install from this instance will need.
     *
     * <p>A protocol declaring at least one phase with {@link DispatchMode#ORDERED_OFFLOAD} also
     * gets the pool those phases are handled on here, for the same reason the table is frozen here:
     * it is per protocol rather than per connection. No thread of it starts until a packet is
     * actually handed to one, and {@link #shutdownOffloadedDelivery()} is what ends it.
     *
     * @param protocol       the definition every connection installed from here speaks
     * @param reads          the direction this end of the conversation reads, which is
     *                       {@link PacketDirection#TO_ACCEPTOR} for the peer that accepted the
     *                       connection and {@link PacketDirection#TO_INITIATOR} for the peer that
     *                       opened it
     * @param maxFrameLength the largest frame a connection installed from here accepts or sends, in
     *                       bytes, from {@code 1} through {@code 2097151}, and normally the same
     *                       number the peer was built with
     * @return an installer for that protocol, safe to share and to install from as often as
     *         connections arrive
     * @throws NullPointerException     if the protocol or the direction is {@code null}
     * @throws IllegalArgumentException if the maximum is not greater than zero, or is larger than
     *                                  any length the wire format's three-byte length prefix can
     *                                  spell
     */
    public static @NotNull ConnexChannel forProtocol(final @NotNull Protocol protocol,
                                                     final @NotNull PacketDirection reads,
                                                     final int maxFrameLength) {
        return forProtocol(protocol, reads, maxFrameLength, DEFAULT_MAX_PENDING_WRITE_BYTES);
    }

    /**
     * Freezes the protocol as {@link #forProtocol(Protocol, PacketDirection, int)} does, with a limit
     * of the caller's own for the bytes that may wait to be written to each connection.
     *
     * <p>A connection's peer that reads more slowly than the connection is written to, or not at all,
     * leaves the bytes of every packet sent to it waiting in memory. Once more than
     * {@code maxPendingWriteBytes} wait, the connection is closed with
     * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics#PENDING_WRITES_ABOVE_LIMIT
     * AC4014}: what was waiting is discarded and the connection's close listeners run. The other
     * connections are not affected. {@link Connection#isWritable()} turns {@code false} well before
     * that, so an application that sends to many connections can hold back on the one whose peer has
     * fallen behind.
     *
     * {@snippet lang=java :
     * // At most one mebibyte waits for any one peer; a peer further behind is disconnected.
     * ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR,
     *         64 * 1024, 1024 * 1024);
     * }
     *
     * @param protocol             the definition every connection installed from here speaks
     * @param reads                the direction this end of the conversation reads
     * @param maxFrameLength       the largest frame a connection installed from here accepts or sends,
     *                             in bytes, from {@code 1} through {@code 2097151}
     * @param maxPendingWriteBytes how many bytes may wait to be written to one connection's peer,
     *                             at least {@code maxFrameLength}; {@link #DEFAULT_MAX_PENDING_WRITE_BYTES}
     *                             is what the overload without this parameter uses
     * @return an installer for that protocol, safe to share and to install from as often as
     *         connections arrive
     * @throws NullPointerException     if the protocol or the direction is {@code null}
     * @throws IllegalArgumentException if the frame limit is out of range, or if the limit for waiting
     *                                  bytes is smaller than the frame limit, which would close a
     *                                  connection over a single packet its own frame limit allows
     * @since 0.1.1
     */
    public static @NotNull ConnexChannel forProtocol(final @NotNull Protocol protocol,
                                                     final @NotNull PacketDirection reads,
                                                     final int maxFrameLength,
                                                     final long maxPendingWriteBytes) {
        checkAndReport(protocol, reads, maxFrameLength, maxPendingWriteBytes);
        return new ConnexChannel(protocol, reads, maxFrameLength, maxPendingWriteBytes, OFFLOAD_THREADS);
    }

    /**
     * Returns an installer for exactly one connection, whose offloaded phases share a pool of a
     * single thread.
     *
     * <p>For {@link Connex#client}, which builds an instance for the one connection it opens and
     * hands it to nothing else. A connection keeps one thread of the pool for its whole life, so every
     * further thread of a pool sized for many connections would never run a packet, and stopping such
     * a pool would start them only to end them again.
     *
     * @param protocol       the definition the connection speaks
     * @param reads          the direction this end of the conversation reads
     * @param maxFrameLength the largest frame the connection accepts or sends, in bytes
     * @return an installer meant for one install
     * @throws NullPointerException     if the protocol or the direction is {@code null}
     * @throws IllegalArgumentException if the maximum is out of range, as for
     *                                  {@link #forProtocol(Protocol, PacketDirection, int)}
     */
    static @NotNull ConnexChannel forOneConnection(final @NotNull Protocol protocol,
                                                   final @NotNull PacketDirection reads,
                                                   final int maxFrameLength) {
        return forOneConnection(protocol, reads, maxFrameLength, DEFAULT_MAX_PENDING_WRITE_BYTES);
    }

    /**
     * Returns an installer for exactly one connection, as
     * {@link #forOneConnection(Protocol, PacketDirection, int)} does, with a limit of the caller's
     * own for the bytes that may wait to be written to it.
     *
     * @param protocol             the definition the connection speaks
     * @param reads                the direction this end of the conversation reads
     * @param maxFrameLength       the largest frame the connection accepts or sends, in bytes
     * @param maxPendingWriteBytes how many bytes may wait to be written to the peer, at least
     *                             {@code maxFrameLength}
     * @return an installer meant for one install
     * @throws NullPointerException     if the protocol or the direction is {@code null}
     * @throws IllegalArgumentException if either limit is out of range, as for
     *                                  {@link #forProtocol(Protocol, PacketDirection, int, long)}
     */
    static @NotNull ConnexChannel forOneConnection(final @NotNull Protocol protocol,
                                                   final @NotNull PacketDirection reads,
                                                   final int maxFrameLength,
                                                   final long maxPendingWriteBytes) {
        checkAndReport(protocol, reads, maxFrameLength, maxPendingWriteBytes);
        return new ConnexChannel(protocol, reads, maxFrameLength, maxPendingWriteBytes, 1);
    }

    /**
     * Checks what both factories were handed, and writes the startup report once per virtual machine.
     *
     * @param protocol       the definition
     * @param reads          the direction this end reads
     * @param maxFrameLength       the frame limit
     * @param maxPendingWriteBytes the limit for bytes waiting to be written to one peer
     * @throws NullPointerException     if the protocol or the direction is {@code null}
     * @throws IllegalArgumentException if the frame limit is out of range, or the limit for waiting
     *                                  bytes is smaller than it
     */
    private static void checkAndReport(final @NotNull Protocol protocol,
                                       final @NotNull PacketDirection reads,
                                       final int maxFrameLength,
                                       final long maxPendingWriteBytes) {
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(reads, "reads");
        // Repeated from the framing handlers on purpose: they are each constructible on their own
        // and keep their own check, and this is the call that was actually handed the number, so it
        // is where a mistake can still be reported before a connection has been accepted.
        if (maxFrameLength <= 0) {
            throw new IllegalArgumentException("A frame limit is the bound on what a connection will hold for "
                    + "one frame and must be greater than zero, but was " + maxFrameLength + ".");
        }
        if (maxFrameLength > FrameDecoder.LARGEST_FRAME_LENGTH) {
            throw new IllegalArgumentException("A frame length is a three-byte VarInt and spans at most "
                    + FrameDecoder.LARGEST_FRAME_LENGTH + " bytes, so a limit of " + maxFrameLength
                    + " is above every length a peer can spell.");
        }
        if (maxPendingWriteBytes < maxFrameLength) {
            throw new IllegalArgumentException("The limit for bytes waiting to be written to a peer must be at "
                    + "least the frame limit of " + maxFrameLength + " bytes, so that one packet the frame "
                    + "limit allows does not close the connection on its own, but was "
                    + maxPendingWriteBytes + ".");
        }
        // Written once per virtual machine, from the one call every path to a connection goes
        // through - the facade's two and the escape hatch alike. After the arguments are checked, so
        // a caller who got them wrong reads their own mistake first rather than a page about the
        // deployment.
        StartupChecks.reportOnce();
    }

    /**
     * Holds what every install needs, having already been given values that were checked.
     *
     * @param protocol       the definition, already checked for {@code null}
     * @param reads          the direction this end reads, already checked for {@code null}
     * @param maxFrameLength       the frame limit, already checked against its range
     * @param maxPendingWriteBytes the limit for bytes waiting to be written to one peer, already
     *                             checked against the frame limit
     * @param offloadThreads       how many threads the pool of the offloaded phases runs, at least
     *                             one; unused for a protocol that declares no offloaded phase
     */
    private ConnexChannel(final @NotNull Protocol protocol,
                          final @NotNull PacketDirection reads,
                          final int maxFrameLength,
                          final long maxPendingWriteBytes,
                          final int offloadThreads) {
        this.protocol = protocol;
        this.table = ProtocolTables.of(protocol);
        this.reads = reads;
        this.writes = opposite(reads);
        this.maxFrameLength = maxFrameLength;
        this.maxPendingWriteBytes = maxPendingWriteBytes;
        this.offload = declaresAnOffloadedPhase(protocol)
                ? new OrderedOffloadDispatcher(offloadThreads)
                : null;
    }

    /**
     * Returns whether any phase of this protocol asked for its packets to be handled off the event
     * loop.
     *
     * <p>Asked once, here, and never again: what a phase declares is fixed when the protocol is
     * built, and the answer decides whether this instance owns a pool at all. A protocol that
     * declares no offloaded phase is the ordinary case and is left owning nothing.
     *
     * @param protocol the definition every connection installed from here speaks
     * @return {@code true} if at least one declared phase named
     *         {@link DispatchMode#ORDERED_OFFLOAD}
     */
    private static boolean declaresAnOffloadedPhase(final @NotNull Protocol protocol) {
        for (final PhaseId phase : protocol.phases()) {
            if (protocol.attributes(phase).dispatchMode() == DispatchMode.ORDERED_OFFLOAD) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns the digest of what a connection exchanged before encryption began.
     *
     * <p>Empty on a connection whose protocol declares no phase requiring encryption, and on one
     * that was already protected when the protocol was installed - TLS from the first byte, where
     * nothing travelled in the clear. The record on those is not recording at all, which is what
     * keeps the cost off the connections that will never read one.
     *
     * <p>Reading the digest closes the record, the same way the handover does: every frame after
     * the first call is left out, and every later call answers the same bytes. Read it at the
     * handover or after it; a call before the handover cuts the prologue short.
     *
     * <p>Bytes rather than anything of this framework's own, deliberately. What a binding does with
     * a prologue is a security claim, and the module that makes it is not this one: this class holds
     * a digest and hands it over, and this project's rule against writing cryptography is why the
     * two are kept apart.
     *
     * @param connection the connection to read
     * @return the digest, or an empty array where there is nothing to describe
     * @throws NullPointerException if the connection is {@code null}
     */
    public static byte @NotNull [] prologueDigest(final @NotNull Connection connection) {
        Objects.requireNonNull(connection, "connection");
        if (!(connection instanceof final InstalledConnection installed)) {
            return new byte[0];
        }
        final PrologueRecord record = installed.channel.attr(PROLOGUE).get();
        return record == null ? new byte[0] : record.freeze();
    }

    /**
     * Returns whether any phase of this protocol requires the channel it speaks over to be encrypted.
     *
     * <p>The one question this module can ask that means "this connection might hand over". Whether
     * it actually does is a {@code CryptoStage}'s business, in a module this one may not name.
     *
     * @param protocol the protocol to read
     * @return whether any phase requires encryption
     */
    private static boolean declaresAnEncryptedPhase(final @NotNull Protocol protocol) {
        for (final PhaseId phase : protocol.phases()) {
            if (protocol.attributes(phase).securityLevel().isAtLeast(SecurityLevel.ENCRYPTED)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Stops the threads this instance's offloaded phases are handled on, once the packets already
     * handed to them have been handled, and returns the future that completes when the last of them
     * has ended.
     *
     * <p>Not optional once offloaded delivery has actually happened: those threads are deliberately
     * not daemon threads, so a JVM whose application has finished does not exit until this has
     * completed. Two instances hold nothing open and cost this call nothing to make: one whose
     * protocol declares no offloaded phase owns no pool at all and answers with a future that is
     * already done, and one whose pool has never handed an executor out - because
     * {@link #install(Channel, ListenerFactory)} was never called - has nothing that could have
     * started a thread and answers the same way, without touching its own pool at all. What this
     * call does not skip is a pool that handed an executor out to an installed connection but whose
     * connection never actually carried a packet through it: that pool's threads may never have
     * started either, but this call cannot tell the difference from here and goes through a real
     * shutdown regardless, which is cheap against a pool that never started and correct against one
     * that did.
     *
     * <p>Graceful rather than immediate: packets already handed over are handled rather than dropped
     * part-way through a conversation. It closes no connection and removes no handler, so a
     * connection whose protocol has an offloaded phase and which is still installed after this call
     * completes is a connection whose next packet of such a phase cannot reach a thread to be
     * handled on. That packet ends its connection, in the same place and the same way a listener
     * throwing does: the refusal is fired into that connection's pipeline and the channel is closed.
     * Uninstall or close the connections first if that matters, which is the ordinary shutdown order
     * anyway.
     *
     * <p>That is what happens to a connection installed before this call, once this call has taken
     * effect. A connection installed after that has taken effect, or a reinstall onto a channel this
     * instance had already chosen a thread for before this call, is a different case and is not
     * ended: it is installed with no thread of the pool at all and its offloaded phases are handled
     * on its own event loop instead, which {@link #install(Channel, ListenerFactory)} documents. The
     * two differ because an install can still choose, in one place and once, while a connection
     * already wired to a thread would have to be re-decided on the path every packet takes. So this
     * call is final for the pool - once it has taken effect the pool hands out no thread at all, and
     * a later install is served inline rather than restarting anything.
     *
     * <p>An install that instead lands in the narrow window before this call has taken effect - after
     * it has been asked for but before that has settled - is a third case, and it is
     * {@link OrderedOffloadDispatcher}'s own documentation, under "Asking for a thread while the pool
     * is being stopped", that says what happens to it rather than this paragraph: such an install may
     * still be given a real thread of the pool this call is stopping, and that thread's pool does go
     * through a real, waiting teardown for it. That is a promise about the pool, not about the
     * connection's own work reaching that thread before the teardown does; a thread handed out and
     * not used immediately can still end its connection with an uncoded rejection rather than the
     * inline fallback described above, and this call does not close that window.
     *
     * <p>Calling it twice is allowed and the second call asks for a shutdown already under way.
     *
     * <p>Callable from any thread; waitable from any thread but one of the pool's own. A listener of
     * an offloaded phase runs on a thread this future is waiting for, so waiting on it there waits
     * for that listener to have finished, which it cannot do while it is waiting - the timed form
     * returns {@code false} having achieved nothing and the untimed one never returns. Ask for the
     * shutdown from there if it has to be asked for from there, and leave the waiting to the thread
     * that is stopping the application.
     *
     * @return the future that completes when every thread of this instance's pool has ended, or an
     *         already-completed one when there is no pool to stop
     */
    public @NotNull Future<?> shutdownOffloadedDelivery() {
        final OrderedOffloadDispatcher pool = this.offload;
        if (pool == null) {
            return ImmediateEventExecutor.INSTANCE.newSucceededFuture(null);
        }
        return pool.shutdownGracefully();
    }

    /**
     * Stops the threads of the offloaded phases as {@link #shutdownOffloadedDelivery()} does, with
     * a quiet period and a timeout of the caller's choosing.
     *
     * <p>For {@link Connex}, which calls it only once every connection this instance served has
     * ended and passes no quiet period: nothing hands the pool work any more, so a wait for silence
     * would only keep the threads, which are not daemon threads, and the virtual machine alive.
     *
     * @param quietPeriod how long a thread waits for no more work before it ends, from {@code 0}
     * @param timeout     the longest a thread waits in total before it ends regardless
     * @param unit        the unit of both durations
     * @return the future that completes when every thread of the pool has ended, or an
     *         already-completed one when there is no pool to stop
     */
    @NotNull Future<?> shutdownOffloadedDelivery(final long quietPeriod, final long timeout,
                                                 final @NotNull TimeUnit unit) {
        final OrderedOffloadDispatcher pool = this.offload;
        if (pool == null) {
            return ImmediateEventExecutor.INSTANCE.newSucceededFuture(null);
        }
        return pool.shutdownGracefully(quietPeriod, timeout, unit);
    }

    /**
     * Installs this protocol into a channel and hands back the connection that speaks it.
     *
     * <p>The listener factory is asked once for every phase the protocol declares, in the order the
     * frozen table indexes them, and it is asked before the engine exists: the connection it is
     * handed is the one this method returns, and it is fully usable as a handle - it may be stored,
     * registered against with {@link Connection#onClose(Connection.CloseListener)} and closed - but
     * {@link Connection#send(Packet)} has nothing to write through until this method returns, and
     * {@link Connection#enterPhase(PhaseId)} nothing to move it with; both say so with an
     * {@link IllegalStateException} rather than pretending otherwise. A listener that wants to speak
     * first, or to move the connection on, does either from its first callback, or from a
     * {@link Connection.CloseListener}, or from the caller after this method has returned.
     *
     * <p>Nothing is added to the pipeline until every listener has been built and both halves of the
     * engine have been constructed, so a factory that throws, a phase whose listener does not
     * implement what its registrations declared, or any other refusal below leaves the channel
     * exactly as it was found - and that includes a
     * {@link Connection#onClose(Connection.CloseListener)} registered against the connection while
     * it was being built: a refusal during this method unregisters it, so a channel that later closes
     * does not run a listener that was handed a connection this method never actually installed.
     *
     * <p>A successful install also asks
     * {@link de.splatgames.aether.connex.core.internal.BlockedLoopDetector} to watch the channel's
     * event loop, so that a handler which stops answering on it is reported with the frame it stopped
     * in rather than as a set of unrelated connections timing out at once. That watch is per loop and
     * not per connection - a loop hosting many connections is watched once - and it is off unless an
     * operator has turned the detector's own logger up, in which case it starts on the next
     * connection to arrive. It is given back by {@link #uninstall(Channel)}, or by the channel
     * closing, whichever happens first.
     *
     * <p>A protocol declaring a phase with {@link DispatchMode#ORDERED_OFFLOAD} also takes one
     * thread out of this instance's pool here, and the connection keeps it for its whole life, so
     * that the packets of such a phase are handled one at a time in the order they arrived. Which
     * thread that is stays recorded on the channel, beside the instance whose pool it came from, so
     * a channel this instance uninstalled from and installs into again keeps the one it already had,
     * as long as this instance's pool has not since been asked to stop - see the next paragraph for
     * what a reinstall that finds it has gets instead - while a channel handed to a second instance
     * of this class is given a thread out of that instance's own pool. It is recorded only once this
     * call has succeeded: an install that refuses leaves the channel as it was found, and that
     * includes the thread it would have used. What the pool costs, when it is built and who ends it
     * is in this class's own documentation, under "Where an offloaded phase's packets are handled,
     * and who owns the threads".
     *
     * <p>An install that reaches this instance once {@link #shutdownOffloadedDelivery()} has taken
     * effect is not refused. It succeeds, takes no thread out of the pool that has stopped, and hands
     * that connection's offloaded phases to its own event loop instead - what a phase declared is
     * still what {@link Protocol#attributes(PhaseId)} answers for it, and nothing is reported as a
     * mistake. The same is true of a reinstall onto a channel this instance had already chosen a
     * thread for: that memo is not trusted once this instance's pool has been asked to stop, because
     * a thread it named while serving may since have been torn down by the same call, and handing it
     * out again would risk ending the connection with an uncoded rejection instead. Both are the one
     * shape in which a connection of an offloaded phase runs its listeners on the loop, so such a
     * listener blocks the loop the way any other handler would; it lasts as long as the connection
     * does, and the connection lasts as long as an application that is shutting down leaves it open.
     * The alternative was to refuse the install, and the reason it was not taken is that this race is
     * reachable without anyone calling anything out of order: an accepted connection installs on its
     * own event loop while another thread closes the server, so a refusal here would end a connection
     * the application had already accepted, over a call the application did not make. A connection
     * already installed keeps the thread it was given and is not degraded - what it does when its
     * packets can no longer reach that thread is under {@link #shutdownOffloadedDelivery()}. An
     * install that instead lands in the narrow window before {@link #shutdownOffloadedDelivery()} has
     * taken effect is neither of these: {@link OrderedOffloadDispatcher}'s own documentation, under
     * "Asking for a thread while the pool is being stopped", is what such an install can be given and
     * what that leaves open.
     *
     * @param channel   the channel to install into, already registered with an event loop and
     *                  already connected to a peer
     * @param listeners what builds the listener for each declared phase
     * @return the connection speaking this protocol over that channel
     * @throws NullPointerException     if the channel or the factory is {@code null}, or if the
     *                                  factory answers {@code null} for some phase
     * @throws IllegalStateException    if the channel is not registered with an event loop, if this
     *                                  call was not made from that event loop, if the channel has no
     *                                  peer address because it is not connected yet, if the channel
     *                                  already carries an installation, or if a handler already sits
     *                                  at {@link PipelineSlots#USER_HANDLER} - installing anyway would
     *                                  put this framework's three handlers at the tail, behind it,
     *                                  which hands it raw fragments on the way in and unframed bytes
     *                                  on the way out
     * @throws IllegalArgumentException if some phase's listener does not implement every listener
     *                                  interface an id registered in that phase and this direction
     *                                  was declared against
     * @throws de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException {@code AC3004}
     *                                  if the phase this protocol declares as the initial one
     *                                  requires an encrypted channel and no handler ahead of the
     *                                  frame decoder is protecting this one - the initial phase is
     *                                  entered by this call rather than through
     *                                  {@link Connection#enterPhase(PhaseId)}, so this is the one
     *                                  place that boundary is checked before a connection exists to
     *                                  check it on
     */
    public @NotNull Connection install(final @NotNull Channel channel,
                                       final @NotNull ListenerFactory listeners) {
        Objects.requireNonNull(channel, "channel");
        Objects.requireNonNull(listeners, "listeners");
        requireOwnEventLoop(channel, "install");
        requireNothingInstalled(channel);
        final SocketAddress peer = channel.remoteAddress();
        if (peer == null) {
            throw new IllegalStateException("A connection answers with the address of the peer it is talking "
                    + "to, and " + channel + " has none yet. Install once the channel is connected - from a "
                    + "ChannelInitializer on an accepted channel, or from a listener on the connect future.");
        }

        final PhaseId initialPhase = this.protocol.initialPhase();
        final ChannelPipeline pipeline = channel.pipeline();
        // The one route into a phase that never passes through PhaseSwitch.enterPhase: a connection
        // is already in its initial phase the moment it exists, with no transition and no packet
        // that caused the move. A phase declared ENCRYPTED and reached only this way - the legal
        // TLS-from-the-first-byte shape - would otherwise never meet the gate at all. Asked before
        // the connection is even constructed, so a refusal here leaves the channel exactly as it was
        // found, the same as every other refusal in this method.
        EncryptionGate.requireAProtectedChannel(pipeline, this.protocol, initialPhase, PipelineSlots.FRAME_DECODER);
        // Chosen once per install and remembered on the channel below, so a connection that enters
        // an offloaded phase, leaves it and enters another one keeps the thread its earlier work was
        // queued on rather than being handed a second one. Null for a protocol with no offloaded
        // phase and for a pool already being shut down, and both engine halves take a null executor
        // as "handle every phase on the event loop" rather than as a mistake.
        final EventExecutor offloadTo =
                this.offload == null ? null : offloadThreadFor(channel, this.offload);
        // One backlog per connection, held by the dispatcher that counts on it and by the connection,
        // whose close ends it from whichever thread the application closes on.
        final OrderedOffloadDispatcher.Backlog backlog =
                offloadTo == null ? null : new OrderedOffloadDispatcher.Backlog();
        final InstalledConnection connection =
                new InstalledConnection(channel, this.protocol, peer, initialPhase, offloadTo, backlog,
                        this.maxPendingWriteBytes);
        try {
            final PacketListener[] perPhase = new PacketListener[this.table.phaseCount()];
            for (int phaseIndex = 0; phaseIndex < perPhase.length; phaseIndex++) {
                final PhaseId phase = this.table.phase(phaseIndex);
                perPhase[phaseIndex] = Objects.requireNonNull(listeners.listenerFor(phase, connection),
                        "the listener for phase " + phase.name());
            }
            final PacketDispatcher dispatcher = new PacketDispatcher(
                    this.table, this.protocol, this.reads, perPhase, initialPhase, offloadTo, backlog);
            final PacketEncoder encoder =
                    new PacketEncoder(this.table, channel.alloc(), this.writes, initialPhase);
            connection.wireTo(encoder,
                    new PhaseSwitch(this.protocol, dispatcher, encoder, connection, pipeline));

            // One record per connection, shared by the two directions, because a prologue is what
            // the connection exchanged rather than what one end sent. Disabled unless this protocol
            // declares a phase that requires encryption: hashing every frame of every connection
            // would be a cost paid by the great majority that never encrypt anything, and this is
            // the one thing core can ask that means "this connection might hand over" without
            // naming aether-connex-crypto, which it may not. Disabled as well on a channel that is
            // protected before the framing layer exists - TLS from the first byte - because nothing
            // it will ever exchange travels in the clear, and no handover would ever close a record
            // started here: it would hash every packet for the connection's whole life.
            final PrologueRecord prologue = declaresAnEncryptedPhase(this.protocol)
                    && !EncryptionGate.protectedBeforeInstall(pipeline)
                    ? PrologueRecord.recording()
                    : PrologueRecord.disabled();
            channel.attr(PROLOGUE).set(prologue);
            pipeline.addLast(PipelineSlots.FRAME_DECODER,
                    new FrameDecoder(this.maxFrameLength, prologue));
            pipeline.addLast(PipelineSlots.FRAME_ENCODER,
                    new FrameEncoder(this.maxFrameLength, prologue));
            pipeline.addLast(PipelineSlots.PACKET_DISPATCHER, dispatcher);
            dispatcher.rememberTheTlsHandlersOfTheInstall(pipeline, PipelineSlots.FRAME_DECODER);
            channel.attr(INSTALLED).set(connection);
            if (offloadTo != null) {
                // Remembered only now, because everything above this line can still refuse the
                // install, and a channel this instance never installed into must not carry a thread
                // out of this instance's pool.
                channel.attr(OFFLOAD_THREAD).set(new PinnedOffloadThread(this, offloadTo));
            }
            connection.watchTheEventLoopForBlocking();
            return connection;
        } catch (final RuntimeException failure) {
            // The channel is left exactly as it was found, and so is its close future: a listener
            // the factory registered against this connection while it was still being built must not
            // outlive the connection it was registered against, or it would run against a connection
            // this method never actually installed the moment the channel eventually closes.
            connection.unregisterCloseListenersAddedBeforeThisConnectionWasWired();
            throw failure;
        }
    }

    /**
     * Returns the thread this channel's offloaded work is to be handed to, choosing one out of this
     * instance's own pool unless this instance has already chosen one for this channel.
     *
     * <p>The choice is remembered against the channel by the caller once the install has succeeded,
     * and it is read back here only when this instance is the one that made it. A choice made by
     * another instance of this class is another pool's thread and is not reused: it is stopped by
     * that instance's own {@link #shutdownOffloadedDelivery()} and by nothing this one does, so a
     * connection of this instance handed that thread would be ended by a shutdown it has nothing to
     * do with and left running by the one it does.
     *
     * <p>A pool {@link #shutdownOffloadedDelivery()} has already been asked for hands nothing out,
     * and this answers {@code null} for it rather than a thread of a pool that is being given up -
     * including for a channel this instance chose a thread for earlier, uninstalled from, and is now
     * being installed into again: {@link OrderedOffloadDispatcher#hasBeenAskedToStop()} is asked
     * before the memo is trusted, and a memo written while the pool was serving is discarded rather
     * than returned once that pool has since been asked to stop, whether that shutdown has completed
     * or is only under way. Trusting it anyway would risk handing a caller a reference into a pool
     * whose thread has already terminated, ending that connection on its first offloaded packet with
     * an uncoded {@link java.util.concurrent.RejectedExecutionException} rather than the "handled
     * inline" fallback {@link #install(Channel, ListenerFactory)} documents. The install then goes
     * ahead with no thread of its own, which is what that method's own documentation says such a
     * connection gets.
     *
     * @param channel the channel being installed into
     * @param pool    this instance's pool, which is where a fresh choice comes from
     * @return the executor this connection's offloaded packets are to be handled on, or {@code null}
     *         if this instance's pool has been asked to stop and either never chose one for this
     *         channel or chose one before it was asked to stop
     */
    private @Nullable EventExecutor offloadThreadFor(final @NotNull Channel channel,
                                                     final @NotNull OrderedOffloadDispatcher pool) {
        final PinnedOffloadThread pinned = channel.attr(OFFLOAD_THREAD).get();
        if (pinned != null && pinned.owner() == this) {
            if (!pool.hasBeenAskedToStop()) {
                return pinned.executor();
            }
            // The pool this channel was pinned to has since been asked to stop, and a thread it
            // handed out earlier is no longer one it stands behind - see the paragraph above. The
            // stale record is cleared rather than left in place, so a channel that later carries a
            // third install finds nothing to read back either, and pool.forConnection() below is
            // asked fresh, which answers null once a shutdown of this pool has taken effect.
            channel.attr(OFFLOAD_THREAD).set(null);
        }
        return pool.forConnection();
    }

    /**
     * Takes this framework's handlers back out of a channel and leaves everything else alone.
     *
     * <p>The three handlers are removed from the tail towards the head - dispatch first, then the
     * frame encoder, then the frame decoder - so that the bytes the decoder gives up on its way out
     * reach the application's handlers rather than a dispatcher that would read a length prefix as a
     * packet id. What that means for a frame that was half-way through is in this class's own
     * documentation, under "Uninstalling, and the frame that was half-way through".
     *
     * <p>{@link PipelineSlots}'s own javadoc calls the pipeline "a check a caller runs and not a
     * wall": nothing here stops an application from removing one of the framework's three handlers by
     * hand before calling this method. So each of the three is removed only if it is still there
     * rather than assumed present - a handler already gone is treated exactly like one this call is
     * about to remove, not like a reason to fail - and the connection is detached and the channel's
     * installation record cleared only after all three removals have been attempted, never before.
     * The alternative - clearing the record first and then removing handlers that might not be there
     * - would leave a channel with some of the three handlers still installed, an attribute already
     * gone, and a connection already discarding every send, recoverable by nothing including a second
     * call to this method, which would find no installation to report.
     *
     * <p>Frames the dispatcher was holding back when it is removed are passed on to the handlers
     * behind it, before the decoder's leftover bytes, as the class documentation describes under
     * "Uninstalling, and the frame that was half-way through" - unless Netty's {@code SslHandler},
     * {@code SniHandler} or {@code OptionalSslHandler} is in front of the framing layer at this call
     * although the connection does not read through TLS - no handover put it there, and either none
     * of the three was there at the install or the first bytes the framing layer read did not come
     * through one - in which case they and the decoder's leftover bytes are discarded
     * and the connection is refused, as described there too. A TLS handler added after this call, or
     * one of the application's own, is not recognized and receives those bytes in the clear. Install
     * the handlers that are to read what is passed on before calling this method.
     *
     * <p>If the dispatcher had turned reading off because it was holding frames back, this call
     * turns it on again, because nothing of this framework is left to do it later. A handler added
     * during the pause that turned reading off itself cannot be told apart from that pause - both
     * are the channel's one {@code autoRead} switch - so a handler that is to keep reading off turns
     * it off after this call returns.
     *
     * <p>The share of the loop watch this connection's install took is given back here too, after the
     * three removals. A channel that closes without ever being uninstalled gives the same share back
     * from its close future, and the one that runs second finds nothing left to give back.
     *
     * <p>What it does not take back is a packet of an offloaded phase that has already been handed
     * to a thread: the dispatcher is out of the pipeline before that packet is handled, and it is
     * handled anyway. Nothing is left holding the channel afterwards - the thread the connection was
     * pinned to serves other connections and outlives this call either way - and nothing that packet
     * does reaches back into the channel. A listener of it that throws is announced into the
     * channel's pipeline, so the application hears about its own listener, and the channel is
     * neither closed nor stopped from reading by a framework that has already stepped out of it.
     *
     * @param channel the channel to take this framework's handlers out of
     * @throws NullPointerException  if the channel is {@code null}
     * @throws IllegalStateException if the channel is not registered with an event loop, if this
     *                               call was not made from that event loop, or if the channel
     *                               carries no installation to remove
     * @throws ProtocolViolationException with {@code AC3006}, after the handlers are out and the
     *                                    channel is closed, if bytes that arrived in the clear were
     *                                    still held behind a TLS handler put in front of the framing
     *                                    layer without a handover, on a connection that did not read
     *                                    through TLS from its first bytes
     */
    public void uninstall(final @NotNull Channel channel) {
        Objects.requireNonNull(channel, "channel");
        requireOwnEventLoop(channel, "uninstall");
        final InstalledConnection connection = channel.attr(INSTALLED).get();
        if (connection == null) {
            throw new IllegalStateException("The channel " + channel + " carries no installation of this "
                    + "framework, so there is nothing to take out of it.");
        }
        final ChannelPipeline pipeline = channel.pipeline();
        final ProtocolViolationException plaintextAheadOfTls =
                CumulationCheck.refuseWhatArrivedBeforeALaterTlsHandler(
                        pipeline, PipelineSlots.FRAME_DECODER, PipelineSlots.PACKET_DISPATCHER);
        if (plaintextAheadOfTls != null) {
            channel.config().setAutoRead(false);
        }
        removeIfPresent(pipeline, PipelineSlots.PACKET_DISPATCHER);
        removeIfPresent(pipeline, PipelineSlots.FRAME_ENCODER);
        removeIfPresent(pipeline, PipelineSlots.FRAME_DECODER);
        connection.detach();
        connection.releaseTheEventLoopWatch();
        channel.attr(INSTALLED).set(null);
        if (plaintextAheadOfTls != null) {
            // Reported as the handover seam reports it: fired before the close, so a handler that
            // reacts still finds the channel open, and thrown after it, for a caller on the loop.
            pipeline.fireExceptionCaught(plaintextAheadOfTls);
            channel.close();
            throw plaintextAheadOfTls;
        }
    }

    /**
     * Ends a connection whose framing layer was still holding plaintext at the instant encryption
     * was switched on, and hands those bytes to the handler now protecting the channel instead where
     * that handler is the one they were meant for.
     *
     * <p>This is the seam an encryption handover calls, on the switch itself, once the handler that
     * takes the channel over is in the pipeline and before anything else is read. The framing layer
     * hands each frame on before it decodes the next one out of the same read, so a peer that writes
     * the packet the switch is bound to and keeps writing leaves the rest waiting in the frame
     * decoder while the switch packet is being handled. Asked here and now, that leftover is a
     * violation; asked one read later it is invisible, because by then it has been decoded and
     * delivered as though the peer had waited.
     *
     * <p>The timing is the whole of what this method is for, and it is why the question is not asked
     * at every phase boundary instead. Bytes waiting in the frame decoder are entirely ordinary at
     * any other moment - they are the next legitimate frame - and only the module that just performed
     * the handover knows that this moment is different. Nothing in this framework's own engine
     * records that a handover has happened rather than that a channel is currently protected, so
     * there is no equivalent point inside the engine at which this could be asked instead.
     *
     * <p>Five things happen on a violation, in this order: the frame decoder discards what it was
     * holding and latches itself into its own refused state, so nothing that arrived in the clear is
     * ever decoded, whether by a later call into this same decoder or by removing it from the
     * pipeline outright; reading stops, so the connection asks for no more; the violation is fired
     * into the pipeline with {@link ChannelPipeline#fireExceptionCaught(Throwable)}, exactly where
     * every other violation this framework reports is fired, and before the close below so that a
     * handler reacting to it still finds the channel it names open; the channel is closed; and only
     * then is the violation thrown to the caller. Firing it into the pipeline as well as throwing it
     * matters because the caller of this method is not always the synchronous, present code a direct
     * call suggests - a handover deferred through {@code channel.eventLoop().execute(...)}, which a
     * listener of an offloaded phase has no alternative to, arrives in a task, and an exception thrown
     * out of a {@link Runnable} an event loop executes this way is caught by the loop itself and only
     * logged, reaching neither a caller nor the pipeline. Firing it into the pipeline means a
     * {@link io.netty.channel.ChannelHandler#exceptionCaught} or a {@link Connection#onClose} still
     * sees it on that path, at the cost of a caller that is present and synchronous seeing it twice -
     * once through {@code exceptionCaught} and once thrown here - which this framework's own
     * dispatcher already tolerates for every other violation it reports the same way. A caller that
     * is itself inside a packet listener sees this framework's dispatcher catch what it throws and
     * announce it to the pipeline exactly as it announces every other violation, on top of what this
     * method has already announced.
     *
     * <p>A channel whose handover installed a TLS handler under
     * {@link PipelineSlots#ENCRYPTION_HANDOVER} is the one case where waiting bytes are not a
     * violation, and nothing above is done for it. A TLS initiator writes its first record the moment
     * its own handler is added rather than waiting for an answer, so on the acceptor that record
     * merges with the switch frame into one read whenever the link merges the two writes, and it is
     * the beginning of the protected channel rather than traffic sent on the plaintext one. Those
     * bytes are handed to that handler - fired, as a complete read event of their own, from the head
     * of the pipeline, which is where it sits, so that nothing between it and the framing layer reads
     * them - and this method returns without throwing. What tells the two cases apart is the handler
     * installed under {@link PipelineSlots#ENCRYPTION_HANDOVER} specifically, read fresh from the
     * pipeline at the instant of this call, and never the content of the waiting bytes: a check that
     * recognized a first record by its own bytes would let a peer wave ordinary piggy-backed
     * plaintext through by writing a record header in front of it, and a check that accepted any
     * {@link io.netty.handler.ssl.SslHandler} anywhere ahead of the framing layer, rather than the one
     * this call's own handover installed, would let a connection that was handed over to TLS once
     * exempt the leftover bytes of an unrelated, later handover that protects nothing.
     *
     * <p>Where the phase being left is plaintext and declares a transition into a phase declared
     * {@link de.splatgames.aether.connex.api.protocol.SecurityLevel#ENCRYPTED}, the packet dispatcher
     * holds back further frames until the event loop has run what a listener queued: in an offloaded
     * phase every frame that arrives while a packet of that phase is with its listener, and in a phase
     * on the event loop every frame after a packet whose listener queued a task. Whether the frames
     * behind a packet are held back is decided when its listener has returned, by the phase the
     * connection is in then: a listener that moved the connection into such a phase out of another
     * has the frames behind its own packet held back too, whether or not it queued a task. Every frame
     * the peer sent after the switch
     * packet is then still held back when this method runs - whether it is called during the read,
     * from the listener of the switch packet itself, or from a task that listener queued before it
     * returned with {@code execute}, {@code submit} or {@code lazyExecute} on the event loop, or in
     * a listener of a future that is notified on the event loop before it returned. Any such frame
     * refuses the channel as above, TLS handler or not, and the held frames are discarded
     * undelivered.
     *
     * <p>The window of a packet is the call of its listener, told by the order of the event loop's
     * queue. It ends with a task queued the moment the listener returned, so whatever is queued
     * later runs outside it, also while the connection has paused behind a later packet; a task
     * queued with {@code SingleThreadEventLoop.executeAfterEventLoopIteration} runs behind that task
     * as well. A task that already waited on the event loop when the listener was called, or when
     * the listener of an offloaded phase was entered, is outside it too. A task that another thread
     * queues while the listener of a packet runs cannot be told from one that listener queued, and
     * belongs to that packet. The peer can time its packets so that a call made by another thread, or
     * by a timer, lands while the listener of one of its later packets runs, so for such a call this
     * refusal does not protect the application: make the call in the listener of the switch packet,
     * or in a task that listener queues before it returns.
     *
     * <p>A call made outside that window is bound to no packet: one from a callback that runs after
     * the listener returned, from a task queued with {@code schedule} that runs after it returned,
     * from another thread, or from a future listener notified only later. The frames read in between
     * have been passed on as plaintext by then, before anything said a handover would come. Such a
     * call - made from a task, in a phase read in the clear, after the connection has handled a
     * packet and while it is not paused behind one - refuses the channel as above, whatever the peer
     * sent. So the same bytes of
     * the peer are judged the same way in every run, where 0.1.2 refused only when the most recent
     * read that produced a frame had produced more than one.
     *
     * <p>The same holds for a call that a task makes after the task itself moved the connection into
     * such a phase, out of a plaintext phase without a declared transition into an encrypted phase,
     * and for a call a task makes in a phase without that transition. The packet that call is bound
     * to was handled where nothing is held back. A warning with the code {@code AC3006} is logged
     * once per protocol and phase, or pair of phases. A listener that enters the phase itself, before
     * it returns, is bound to its packet; so is one of an offloaded phase that asks for the phase
     * with {@code requestPhase}, from whichever thread while that listener runs, because what follows
     * that call is held back until the move is made and the event loop has run what was queued
     * behind it. A {@code requestPhase} or {@code sendAndRequestPhase} that another thread makes while
     * no listener of the connection runs, or whose move is declined, holds back what follows it as
     * well but binds no call to a packet, and neither does a move a task makes out of an offloaded
     * phase while nothing of the connection waits for the offload thread. The callback of
     * {@code UnexpectedPacketPolicy.custom} counts as a listener on the event loop.
     *
     * <p>A call made from a task while the connection is paused behind a packet is refused, TLS
     * handler or not, when the read that carried that packet produced more than one frame: it also
     * refuses a peer that bundled packets ahead of the switch packet, as in 0.1.1. A call made by the
     * listener of the switch packet itself is not - during that read, or, where the switch packet was
     * itself held back behind an earlier packet of its read, when the dispatcher passes it on
     * afterwards: frames ahead of the switch packet in the same read are ordinary, and whatever came
     * behind it is still waiting or held back and judged as described above. A call made before the
     * connection has handled any packet is accepted.
     *
     * <p>A channel with no protocol installed is accepted and answers nothing: it has no frame
     * decoder, so nothing was read early. That is the ordinary case for a handover made before
     * {@link #install(Channel, ListenerFactory)}, where a connection encrypted from its first byte is
     * taken over before there is a framing layer at all.
     *
     * {@snippet lang=java :
     * // On the channel's own event loop, in whatever installed the handler that protects it, and
     * // under the published slot - this method asks about that slot specifically, not about any
     * // SslHandler that happens to be somewhere in the pipeline.
     * channel.pipeline().addFirst(PipelineSlots.ENCRYPTION_HANDOVER, protector);
     * ConnexChannel.refusePlaintextPiggyBackedOnAHandover(channel);
     * }
     *
     * @param channel the channel encryption has just been switched on for
     * @throws NullPointerException  if the channel is {@code null}
     * @throws IllegalStateException if the channel is not registered with an event loop, or if this
     *                               call was not made from that event loop - the cumulated bytes
     *                               belong to that loop and are not safe to read from another
     * @throws de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException {@code AC3006}
     *                               if the frame decoder was holding bytes and the handler installed
     *                               under {@link PipelineSlots#ENCRYPTION_HANDOVER} is not protecting
     *                               the channel, if the packet dispatcher held back frames the peer sent
     *                               after the switch packet, if this call is made from a task and
     *                               the read that carried the switch packet produced more than one
     *                               frame, or if this call is made from a task in a phase read in
     *                               the clear, after the connection has handled a packet and while
     *                               it is not paused behind one; the waiting
     *                               bytes and held frames have then been discarded undelivered, the
     *                               decoder refused, the violation fired into the pipeline and the
     *                               channel closed before this method throws it
     */
    public static void refusePlaintextPiggyBackedOnAHandover(final @NotNull Channel channel) {
        Objects.requireNonNull(channel, "channel");
        requireOwnEventLoop(channel, "check");
        // Closed here, before the check and whatever it decides, because this is the handover: every
        // frame the record was to cover has been exchanged and the next one belongs to the encrypted
        // conversation. Frozen even when the check then refuses the connection, so that a caller
        // reading the digest afterwards reads what was exchanged rather than a value still moving.
        final PrologueRecord prologue = channel.attr(PROLOGUE).get();
        if (prologue != null) {
            prologue.freeze();
        }
        try {
            CumulationCheck.requireAnEmptyCumulation(channel.pipeline(), PipelineSlots.FRAME_DECODER,
                    PipelineSlots.ENCRYPTION_HANDOVER, PipelineSlots.PACKET_DISPATCHER);
            if (channel.pipeline().get(PipelineSlots.PACKET_DISPATCHER)
                    instanceof final PacketDispatcher dispatcher) {
                // What the framing layer reads from here on came through the handler this handover
                // just put in front of it, and an uninstall later passes it on as such.
                dispatcher.trustTheTlsHandlersAheadOfFraming(channel.pipeline(), PipelineSlots.FRAME_DECODER);
            }
        } catch (final ProtocolViolationException violation) {
            // Closed here rather than by the check, which holds no channel by design, and closed
            // before the violation leaves this method so that no caller can carry on with a
            // connection whose next frame was read in the clear. Fired into the pipeline before that
            // close, as well as thrown after it, because a call made through
            // channel.eventLoop().execute(...) reaches this method's caller through neither a return
            // value nor a propagated exception - the executor swallows what a Runnable throws - and
            // the pipeline is the one route left that an asynchronous caller can still be listening
            // on.
            channel.config().setAutoRead(false);
            if (channel.pipeline().get(PipelineSlots.PACKET_DISPATCHER)
                    instanceof final PacketDispatcher dispatcher) {
                // Whatever the check refused, nothing held back or taken back from the offload thread
                // is passed on after it, also not to a phase that declared delivery after close.
                dispatcher.refuseHeldFrames();
            }
            channel.pipeline().fireExceptionCaught(violation);
            channel.close();
            throw violation;
        }
    }

    /**
     * Returns everything this framework knows about a connection, over as many lines as it takes.
     *
     * <p>This is where a description of a connection is reached from, and it is a method here
     * rather than one on {@link Connection} because a connection handle may not reach the package
     * {@link Describable} lives in. The handle
     * {@link #install(Channel, ListenerFactory)} returns implements that interface, and this call is
     * what says so: a description that could only be found by guessing at an {@code instanceof} is a
     * diagnostic nobody obtains.
     *
     * <p>Four parts, in this order and no other, for a connection whose current phase this
     * connection's own protocol declares:
     *
     * <ol>
     *   <li>the headline, which is exactly what the connection's own {@code toString()} returns,
     *       naming the peer and the phase;</li>
     *   <li>one entry naming the phase the connection is in and what that phase was declared with,
     *       spelled by {@link PhaseAttributes} itself, which is the same spelling
     *       {@link de.splatgames.aether.connex.api.registry.Protocol#describe()} uses for a phase;</li>
     *   <li>a detail naming the security level, which is what the phase <em>requires</em> of the
     *       channel and never a reading of the channel itself - nothing here observes whether a
     *       connection is actually encrypted, and the line says so in its own words;</li>
     *   <li>a detail naming the dispatch mode the phase declared.</li>
     * </ol>
     *
     * <p>A connection can be moved into a phase its own protocol does not declare - {@link #recordPhase}
     * is package-private and documented as checking nothing, which is exactly the seam
     * {@link PhaseSwitch} reaches through, and a defensive caller in this same package can reach it
     * too. For a connection caught in that state this method answers two parts instead of four: the
     * headline, and one entry saying the phase is not one the protocol declares, in the same shape
     * the foreign-connection branch below uses for what it does not know. This is a diagnostic, not a
     * boundary check, and it does not throw {@link IllegalArgumentException} the way
     * {@link de.splatgames.aether.connex.api.registry.Protocol#attributes(PhaseId)} does for the same
     * phase, because a person reading a description while something has already gone wrong is the
     * one caller this method must never fail on.
     *
     * <p>The phase is read once, so all four parts name one phase: the one in force at the instant
     * of the call. That is the same snapshot {@link Connection#phase()} answers with, and for the
     * same reason - a connection may enter another phase on its event loop while this is being
     * assembled elsewhere. Nothing else in the description can move: what a phase declares is fixed
     * when the protocol is built.
     *
     * <p>The peer's address is the only part of the output that is made outside this process. It is
     * not TCP-only trusted input in general - a Netty domain-socket channel's accepted peer chooses
     * its own abstract-namespace name - so it is flattened onto one line rather than allowed to break
     * the layout, every remaining control character in it is replaced by a space, and the result is
     * bounded to {@value #MAX_PEER_ADDRESS_LENGTH} characters. Everything else - the phase's name, its
     * security level and its dispatch mode - was written by the developer who declared the protocol,
     * never by the peer.
     *
     * <p>Safe to call from any thread, including one that is not the connection's event loop. It
     * reads a final field and one that is safely published, and nothing that the event loop writes:
     * a description assembled off the loop from state mutated on it would be the same mistake this
     * framework refuses to hand out a {@link io.netty.channel.ChannelHandlerContext} to prevent.
     *
     * <p>A line per part, built on demand. It is diagnostic output: call it when a person is going
     * to read it, never on the path a packet takes.
     *
     * {@snippet lang=java :
     * Connection connection = connex.install(channel, listeners);
     *
     * String text = ConnexChannel.describe(connection);
     * // Connection[peer=/198.51.100.7:49312, phase=login]
     * //   in phase "login", which declares PhaseAttributes[policy=close, securityLevel=PLAINTEXT,
     * //       dispatchMode=EVENT_LOOP]
     * //     the security level, PLAINTEXT, is what this phase requires of the channel it speaks
     * //       over rather than a reading of this one: nothing here observes whether this
     * //       connection is encrypted
     * //     the dispatch mode, EVENT_LOOP, is where this phase declares its packets are handled
     * //       once they have been decoded
     * // An entry and a detail are each one line. The lines above are wrapped to fit this page,
     * // not by this method.
     * }
     *
     * @param connection the connection to describe, normally one
     *                   {@link #install(Channel, ListenerFactory)} handed back
     * @return the connection in full, with no trailing line separator
     * @throws NullPointerException if the connection is {@code null}
     */
    public static @NotNull String describe(final @NotNull Connection connection) {
        Objects.requireNonNull(connection, "connection");
        // Narrowed to this class's own InstalledConnection rather than to the wider Describable
        // interface: InstalledConnection implements Describable too, and instanceof Describable would
        // also match a user's own Connection implementation that happens to implement Describable as
        // well. Delegating to that arbitrary implementation would hand this @NotNull method a
        // describe() that is free to return null, and would let it throw out of the one call this
        // method's own documentation promises never throws. Everything that is not this class's own
        // InstalledConnection is answered below with what is actually known about it, which is its
        // class and nothing else.
        if (connection instanceof final InstalledConnection installed) {
            return installed.describe();
        }
        // A connection this framework did not install is not a mistake and is not refused with a
        // ClassCastException: it is answered with what is actually known about it, which is its
        // class and nothing else. Refusing here would put a throw on the one path a person takes
        // when something has already gone wrong. The class name is a JVM binary class name, which
        // cannot carry a line terminator, so it needs no flattening the way the peer's address does.
        return Describable.Description.of("Connection[not installed by this framework]")
                .entry("this connection is a " + connection.getClass().getName()
                        + ", which ConnexChannel did not install, so the phase it is in, the "
                        + "security level that phase declares and its dispatch mode are not known "
                        + "here")
                .render();
    }

    /**
     * Removes the handler at the given slot if one is still there, and does nothing otherwise.
     *
     * <p>{@code ChannelPipeline.remove(String)} throws {@link java.util.NoSuchElementException} for a
     * name that is not present, which {@link #uninstall(Channel)} must not let escape: a caller who
     * removed one of this framework's handlers by hand before calling {@link #uninstall(Channel)} has
     * not done anything this class forbids, per {@link PipelineSlots}'s own "check, not a wall"
     * documentation.
     *
     * @param pipeline the pipeline being uninstalled from
     * @param slot     the slot to remove a handler from, if one is there
     */
    private static void removeIfPresent(final @NotNull ChannelPipeline pipeline, final @NotNull String slot) {
        if (pipeline.get(slot) != null) {
            pipeline.remove(slot);
        }
    }

    /**
     * Refuses a call made anywhere but on the channel's own event loop.
     *
     * @param channel the channel being installed into or uninstalled from
     * @param verb    what the caller asked for, named in the refusal so the message reads as the
     *                sentence the caller wrote
     * @throws IllegalStateException if the channel is not registered with an event loop, or if the
     *                               calling thread is not that event loop
     */
    private static void requireOwnEventLoop(final @NotNull Channel channel, final @NotNull String verb) {
        if (!channel.isRegistered()) {
            throw new IllegalStateException("A channel is " + verb + "ed on the event loop it is registered "
                    + "with, and " + channel + " is registered with none. A channel has one from the moment "
                    + "it is registered until it has closed and been deregistered again.");
        }
        if (!channel.eventLoop().inEventLoop()) {
            throw new IllegalStateException("A channel is " + verb + "ed on its own event loop, and this call "
                    + "was made from " + Thread.currentThread().getName() + ". Wrap it in "
                    + "channel.eventLoop().execute(...), or make it from a ChannelInitializer, which already "
                    + "runs there.");
        }
    }

    /**
     * Refuses a channel that already carries an installation, whether recorded by this class or
     * merely present in the pipeline under one of the framework's names - or a channel that already
     * holds a handler at {@link PipelineSlots#USER_HANDLER}, which this method's own install would
     * otherwise mis-position.
     *
     * <p>{@link PipelineSlots#USER_HANDLER} is documented to sit behind both framing handlers so that
     * a handler there sees a whole frame in and only ever writes a framed payload out. Appending the
     * framework's three handlers at the tail, as {@link #install(Channel, ListenerFactory)} does,
     * leaves a handler already occupying that slot in front of all three instead - upstream of the
     * decoder on reads, so it would be handed raw, unframed fragments rather than a whole frame, and
     * downstream of the encoder on writes, so anything it writes would reach the wire with no length
     * prefix and desynchronise the peer. Refusing the install rather than silently mis-positioning
     * that handler is the only option that does not corrupt the stream.
     *
     * @param channel the channel about to be installed into
     * @throws IllegalStateException if an installation is recorded on the channel, if any of the
     *                               framework's three slots is already occupied, or if a handler
     *                               already sits at {@link PipelineSlots#USER_HANDLER}
     */
    private static void requireNothingInstalled(final @NotNull Channel channel) {
        if (channel.attr(INSTALLED).get() != null) {
            throw new IllegalStateException("The channel " + channel + " already carries an installation of "
                    + "this framework. One channel speaks one protocol; uninstall before installing another.");
        }
        for (final String slot : new String[]{
                PipelineSlots.FRAME_DECODER, PipelineSlots.FRAME_ENCODER, PipelineSlots.PACKET_DISPATCHER}) {
            if (channel.pipeline().get(slot) != null) {
                throw new IllegalStateException("The pipeline of " + channel + " already holds a handler at "
                        + slot + ", which is one of this framework's own slots, so installing would collide "
                        + "with it.");
            }
        }
        if (channel.pipeline().get(PipelineSlots.USER_HANDLER) != null) {
            throw new IllegalStateException("The pipeline of " + channel + " already holds a handler at "
                    + PipelineSlots.USER_HANDLER + ". This install would append its own three handlers at "
                    + "the tail, behind that handler, which would hand it raw fragments on the way in and "
                    + "unframed bytes on the way out - exactly what " + PipelineSlots.USER_HANDLER
                    + " is documented to prevent. Install this protocol first, then address that handler's "
                    + "slot afterward with "
                    + "addBefore(PipelineSlots.PACKET_DISPATCHER, PipelineSlots.USER_HANDLER, handler).");
        }
    }

    /**
     * Returns the direction a connection writes, given the one it reads.
     *
     * @param reads the direction this end reads
     * @return the other direction, which is the one this end writes
     */
    private static @NotNull PacketDirection opposite(final @NotNull PacketDirection reads) {
        return reads == PacketDirection.TO_ACCEPTOR
                ? PacketDirection.TO_INITIATOR
                : PacketDirection.TO_ACCEPTOR;
    }

    /**
     * Returns the given text with every line break in it replaced by a space.
     *
     * <p>A description gives every part exactly one line and refuses a part that carries a line
     * terminator, and a log line that carries one has had a second line injected into it. The one
     * value this framework renders that it did not write itself and that can carry a line terminator
     * - the peer's address, made by whatever channel implementation the application handed over -
     * comes through here first, so that an odd value is flattened onto the line it belongs on instead
     * of throwing out of a diagnostic.
     *
     * @param text the text to put on one line
     * @return the same text with each line break replaced by one space
     */
    private static @NotNull String onOneLine(final @NotNull String text) {
        return LINE_TERMINATOR.matcher(text).replaceAll(" ");
    }

    /**
     * Returns the peer's address, made safe for a description: every line break replaced by a space,
     * every remaining control character replaced by a space, and the result truncated to
     * {@link #MAX_PEER_ADDRESS_LENGTH} characters.
     *
     * <p>The peer's address is the one part of a connection's description made outside this process.
     * For a TCP channel the operating system chooses it, but for a Netty domain-socket channel the
     * accepted peer picks its own abstract-namespace name, so it is not TCP-only trusted input in
     * general. Flattening its line breaks is enough to keep {@link Describable.Description} from
     * refusing it, but not enough to keep it safe to print: a control character such as {@code ESC}
     * is an escape sequence to a terminal and {@code NUL} truncates the line for several log
     * consumers, and neither of those is a line terminator. Every {@link Character#isISOControl(int)}
     * code point is replaced the same way a line terminator is, and the whole thing is bounded in
     * length afterward so that a long address cannot turn one diagnostic line into a paragraph.
     *
     * @param address the peer's address, already rendered as text
     * @return the same text, flattened, with every control character replaced by a space and
     * truncated to {@link #MAX_PEER_ADDRESS_LENGTH} characters
     */
    private static @NotNull String sanitizedPeerAddress(final @NotNull String address) {
        final String flattened = onOneLine(address);
        final StringBuilder withoutControlCharacters = new StringBuilder(flattened.length());
        flattened.codePoints().forEach(codePoint -> withoutControlCharacters
                .appendCodePoint(Character.isISOControl(codePoint) ? ' ' : codePoint));
        final String sanitized = withoutControlCharacters.toString();
        if (sanitized.length() <= MAX_PEER_ADDRESS_LENGTH) {
            return sanitized;
        }
        return sanitized.substring(0, MAX_PEER_ADDRESS_LENGTH) + PEER_ADDRESS_TRUNCATED_SUFFIX;
    }

    /**
     * The thread a channel's offloaded work is handled on, and the instance of this class whose pool
     * it came out of.
     *
     * <p>A pair rather than the executor alone, because the executor alone cannot answer the one
     * question a later install has to ask: whether the thread remembered here is a thread this
     * instance is entitled to reuse, or one belonging to a pool it neither hands work to nor shuts
     * down.
     *
     * @param owner    the instance of this class that chose the thread, compared by identity
     * @param executor the thread that instance chose for this channel
     * @author Erik Pförtner
     * @since 0.1.0
     */
    private record PinnedOffloadThread(ConnexChannel owner, EventExecutor executor) {
    }

    /**
     * Writes the phase a connection this class installed has moved into onto that connection's own
     * copy of it.
     *
     * <p>{@link Connection#phase()} needs a third, safely-published copy of the phase, described in
     * {@link InstalledConnection#phase}, because neither engine holder's own copy may become
     * {@code volatile}. This method is the seam {@link PhaseSwitch} reaches to keep that third copy
     * in step with the two it has just written, and it is the last of the three writes for the reason
     * that class documents. It is package-private because {@link InstalledConnection} is private to
     * this class: a mechanism sharing this package can reach the copy through here without this
     * package's internals being widened for it.
     *
     * <p>It moves one copy and checks nothing. Whether the phase may be entered at all is
     * {@link PhaseSwitch}'s question, asked of the protocol before any of the three copies is
     * touched; a caller reaching this method directly moves what {@link Connection#phase()} answers
     * with and leaves the engine where it was.
     *
     * @param connection the connection to move, which must be one this class's own
     *                   {@link #install(Channel, ListenerFactory)} returned
     * @param newPhase   the phase it has moved into
     * @throws ClassCastException if the connection was not returned by this class's own install
     */
    static void recordPhase(final @NotNull Connection connection, final @NotNull PhaseId newPhase) {
        ((InstalledConnection) connection).recordPhase(newPhase);
    }

    /**
     * The connection an install hands back: one channel, one encoder and the phase both are in.
     *
     * <p>Everything this class decides is decided on the channel's own event loop, which is what
     * lets the encoder's plain fields stay plain. A send, a phase change or a close arriving from
     * anywhere else is put into this connection's own queue, {@link #handedOver}, before the call
     * returns, and the loop is asked to work through that queue. A call made on the loop works
     * through the same queue first and only then acts, so a call that returned on another thread
     * before a call on the loop was made is carried out before it - the ordering {@link Connection}
     * promises across threads is that queue. The loop's own task queue is not enough for it: a call
     * on the loop acts at once and would overtake every task still waiting there.
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    private static final class InstalledConnection implements Connection, Describable {

        /**
         * How long {@link #close()} waits for the writes already handed to {@link #send(Packet)} to
         * leave before closing anyway: two seconds.
         *
         * <p>{@link Connection} requires a bound and leaves the number to the implementation. Netty's
         * own close fails whatever has not left rather than waiting for it, so waiting is this
         * class's job; and a peer that has stopped reading fills the outbound buffer forever, so the
         * wait is bounded rather than open-ended. Two seconds is long enough for a goodbye packet to
         * cross a slow link and short enough that a peer which has stopped reading cannot hold the
         * connection, its buffers and its event loop slot for longer than that.
         */
        private static final long WRITE_DRAIN_MILLIS = 2_000L;

        /**
         * How long {@link #close()} waits, once the last write has left and the output has been
         * shut down, for the peer to close its side before closing anyway: two seconds.
         *
         * <p>Closing a socket that still has unread bytes of the peer makes the operating system
         * answer with a reset, and a reset makes the peer's system throw away whatever it had
         * received and not yet handed to the program - the last packets this end sent among them.
         * So the output is shut down first, which tells the peer that nothing more is coming, and
         * what the peer still sends is read and discarded until it closes. A peer that never closes
         * cannot hold the connection open beyond this bound.
         */
        private static final long PEER_CLOSE_MILLIS = 2_000L;

        /**
         * The channel this connection speaks over, which the framework did not create.
         */
        private final Channel channel;

        /**
         * The definition this connection speaks, held so that a description can say what the phase
         * it is in was declared with. Immutable and frozen before any connection exists, so reading
         * it from a thread that is not the event loop reads the same answer the loop would.
         */
        private final Protocol protocol;

        /**
         * The peer's address, read once while the channel was connected so that a close listener
         * still has something to log the peer by afterwards.
         */
        private final SocketAddress remoteAddress;

        /**
         * The one thread this connection's offloaded packets are handled on, or {@code null} for a
         * protocol that declares no offloaded phase.
         *
         * <p>Held for one question, asked by {@link #enterPhase(PhaseId)}: whether the caller is a
         * listener this connection has a packet out with. Nothing here hands work to it - the
         * dispatcher holds the same executor and is what does the handing over - so this is a
         * thread's identity rather than a route to it.
         */
        private final @Nullable EventExecutor offload;

        /**
         * What waits for {@link #offload}, counted by this connection's dispatcher, or {@code null}
         * for a protocol that declares no offloaded phase. Held so that {@link #close()} can end it
         * from any thread: packets still waiting are skipped from that moment, unless their phase
         * declared delivery after close.
         */
        private final OrderedOffloadDispatcher.@Nullable Backlog backlog;

        /**
         * The application's own state, one instance for the life of this connection.
         */
        private final ConnectionAttributes attributes = new ConnectionAttributes();

        /**
         * Every send, phase change and close a thread that is not the event loop handed over and the
         * loop has not carried out yet, in the order those calls returned.
         *
         * <p>Added to from any thread, before the call that adds returns, and worked through on the
         * event loop alone by {@link #carryOutWhatWasHandedOver()} - both from the task each such
         * call schedules and at the start of every send, phase change and close made on the loop
         * itself. That second place is what keeps a call on the loop from overtaking one that
         * returned earlier on another thread.
         */
        private final Queue<Runnable> handedOver = new ConcurrentLinkedQueue<>();

        /**
         * The phase this connection is in, and the third copy of it.
         *
         * <p>{@link PacketDispatcher} and {@link PacketEncoder} hold the other two, and both are
         * plain fields that may not become {@code volatile}: they are read once per packet on one
         * event loop, and a fence there would say the frozen table behind them is still being
         * written to. {@link #phase()} is called from any thread, so the copy that answers it is the
         * one that can afford to be published safely, and this is that copy.
         *
         * <p>Written once at construction, from the initial phase the protocol declares, and from
         * then on through {@link #recordPhase(PhaseId)}, which {@link PhaseSwitch} calls on the event
         * loop once it has written the other two.
         */
        private volatile PhaseId phase;

        /**
         * What turns a packet into a payload, wired in by
         * {@link ConnexChannel#install(Channel, ListenerFactory)} once the listeners it needed have
         * been built. Written and read on the event loop alone.
         *
         * <p>{@code null} until that wiring happens is also how {@link #onClose(CloseListener)} tells
         * whether it is being called while this connection is still being installed, which is the
         * only window in which a registration might need to be unwound - see
         * {@link #unregisterCloseListenersAddedBeforeThisConnectionWasWired()}.
         */
        private @Nullable PacketEncoder encoder;

        /**
         * What moves all three copies of this connection's phase, wired in beside {@link #encoder}
         * by {@link ConnexChannel#install(Channel, ListenerFactory)}. Written and read on the event
         * loop alone, and {@code null} for exactly the window {@link #encoder} is.
         */
        private @Nullable PhaseSwitch phaseSwitch;

        /**
         * Every close listener registered while {@link #encoder} was still {@code null}, so a failed
         * install can remove them again. Written and read on the event loop alone, and cleared once
         * {@link #wireTo(PacketEncoder, PhaseSwitch)} has run, because a registration made after that point is a
         * connection this class no longer needs to be able to unwind.
         */
        private final List<GenericFutureListener<ChannelFuture>>
                closeListenersAddedWhileNotYetWired = new ArrayList<>();

        /**
         * Whether this framework's handlers have been taken back out of the channel, after which a
         * payload written here would reach the wire unframed. Event loop only.
         */
        private boolean detached;

        /**
         * This connection's share of the watch on the event loop it runs on, wired in at the end of
         * a successful install and given back by whichever of the uninstall and the channel's own
         * close comes first. Event loop only, and the shared handle that releases nothing whenever
         * the detector is disabled.
         */
        private @Nullable BlockedLoopDetector.Watch loopWatch;

        /**
         * The close-future registration that gives {@link #loopWatch} back when the channel closes,
         * held so that it can be taken off again the moment the watch has been given back another
         * way. Without that, an application that installs and uninstalls on one channel that stays
         * open - which both methods are documented to allow - leaves a registration on the close
         * future for every cycle, and the channel's own promise grows one entry a cycle for as long
         * as it lives. Event loop only, and {@code null} once the share has been released.
         */
        private @Nullable GenericFutureListener<ChannelFuture> releaseTheWatchWhenTheChannelCloses;

        /**
         * Whether a close has been started, so that the second call does nothing. Event loop only.
         */
        private boolean closing;

        /**
         * Whether {@link #carryOutWhatWasHandedOver()} is announcing that something handed over
         * failed, so that a handler told of it which calls back into this connection does not have
         * the rest of the queue carried out before the close the failure leads to. Event loop only.
         */
        private boolean announcingAFailure;

        /**
         * Whether {@link #carryOutWhatWasHandedOver()} is running an action another thread handed
         * over, so that a write failing inside it is announced before the connection closes rather
         * than after. Event loop only.
         */
        private boolean carryingOutAHandedOverCall;

        /**
         * The promise of the most recent write, which a close waits on because the writes before it
         * on one channel are done by the time it is. Event loop only.
         */
        private @Nullable ChannelFuture lastWrite;

        /**
         * How many bytes may wait to be written to the peer before this connection is closed with
         * {@code AC4014}, as {@link ConnexChannel#forProtocol(Protocol, PacketDirection, int, long)}
         * was given it.
         */
        private final long maxPendingWriteBytes;

        /**
         * What every write that has not finished by the time {@link #sendNow(Packet)} returns is
         * watched with, so that one failing later closes this connection as one failing at once does.
         * One instance for the life of the connection rather than one per write.
         *
         * <p>The answer is put on the event loop as a task of its own rather than given inside the
         * notification. A write that is still waiting is failed by every close of the channel, also
         * one somebody else started, and a handler nearer the socket - Netty's SSL handler among them -
         * fails it while that close is still under way and the channel still reports itself open.
         * Asked a moment later, the channel says whether the failure was part of that ending, in which
         * case it is not news, or whether the connection is still open after it, in which case it is
         * announced and the connection is closed.
         */
        private final ChannelFutureListener closeIfTheWriteFailed = this::closeLaterIfTheWriteFailed;

        /**
         * Creates the handle for one channel, before the engine behind it exists.
         *
         * @param channel       the channel this connection speaks over
         * @param protocol      the definition this connection speaks
         * @param remoteAddress the peer's address, read while the channel was connected
         * @param initialPhase  the phase the protocol says a connection starts in
         * @param offload       the thread this connection's offloaded packets are handled on, or
         *                      {@code null} for a protocol that declares no offloaded phase
         * @param backlog       what waits for that thread, given exactly when the thread is
         * @param maxPendingWriteBytes how many bytes may wait to be written to the peer before this
         *                             connection is closed with {@code AC4014}
         */
        InstalledConnection(final @NotNull Channel channel,
                            final @NotNull Protocol protocol,
                            final @NotNull SocketAddress remoteAddress,
                            final @NotNull PhaseId initialPhase,
                            final @Nullable EventExecutor offload,
                            final OrderedOffloadDispatcher.@Nullable Backlog backlog,
                            final long maxPendingWriteBytes) {
            this.channel = channel;
            this.protocol = protocol;
            this.remoteAddress = remoteAddress;
            this.phase = initialPhase;
            this.offload = offload;
            this.backlog = backlog;
            this.maxPendingWriteBytes = maxPendingWriteBytes;
        }

        /**
         * Hands this connection the encoder its sends go through and the mechanism its phase changes
         * go through, on the event loop the install runs on.
         *
         * @param packetEncoder the encoder built for this connection
         * @param switchOfPhase what moves this connection's three copies of the phase, built for it
         *                      too
         */
        void wireTo(final @NotNull PacketEncoder packetEncoder, final @NotNull PhaseSwitch switchOfPhase) {
            this.encoder = packetEncoder;
            this.phaseSwitch = switchOfPhase;
            this.closeListenersAddedWhileNotYetWired.clear();
        }

        /**
         * Removes every close listener {@link #onClose(CloseListener)} registered while this
         * connection was still being built, because the install that was building it failed.
         *
         * <p>Called only from the failure branch of
         * {@link ConnexChannel#install(Channel, ListenerFactory)}, before the exception that failed it
         * leaves that method. A connection this failed and never installed must not run a listener
         * against itself later, when the channel it was never actually wired to eventually closes.
         */
        void unregisterCloseListenersAddedBeforeThisConnectionWasWired() {
            for (final GenericFutureListener<ChannelFuture> listener : this.closeListenersAddedWhileNotYetWired) {
                this.channel.closeFuture().removeListener(listener);
            }
            this.closeListenersAddedWhileNotYetWired.clear();
        }

        /**
         * Writes the phase this connection has moved into onto its own copy of it.
         *
         * <p>{@link PacketDispatcher} and {@link PacketEncoder} hold the other two copies, described
         * beside {@link #phase}; this is the seam {@link PhaseSwitch} reaches to keep this one in
         * step with them, through {@link ConnexChannel#recordPhase(Connection, PhaseId)}, because
         * this class is private to {@link ConnexChannel}. Called on the event loop, to match every
         * other write to a copy of a phase.
         *
         * @param newPhase the phase this connection has moved into
         */
        void recordPhase(final @NotNull PhaseId newPhase) {
            this.phase = newPhase;
        }

        /**
         * Records that this framework's handlers have left the pipeline, after which nothing more is
         * sent.
         */
        void detach() {
            this.detached = true;
        }

        /**
         * Asks for this connection's event loop to be watched for a handler that stops answering, and
         * arranges for the share to be given back when the channel closes.
         *
         * <p>Called at the very end of a successful install, on that loop's own thread, which is the
         * thread {@link BlockedLoopDetector#watch(EventLoop)} requires and the one a report would
         * read a stack trace off. A loop hosting a thousand connections is watched once:
         * the detector counts the shares and probes the loop rather than the connection, which is
         * what keeps the cost proportional to loops rather than to connections.
         *
         * <p>The share is released by the first of two events, because either can happen without the
         * other: a channel that closes without ever being uninstalled, and an uninstall that hands a
         * still-open channel back to the application. Releasing twice is what
         * {@link BlockedLoopDetector.Watch#release()} is documented to allow.
         */
        void watchTheEventLoopForBlocking() {
            final BlockedLoopDetector.Watch watch = BlockedLoopDetector.forThisJvm().watch(this.channel.eventLoop());
            final GenericFutureListener<ChannelFuture> release = closed -> watch.release();
            this.loopWatch = watch;
            this.releaseTheWatchWhenTheChannelCloses = release;
            this.channel.closeFuture().addListener(release);
        }

        /**
         * Gives this connection's share of the watch on its event loop back, and does nothing if it
         * has already been given back.
         *
         * <p>The close-future registration that would have given the same share back is taken off
         * here as well, because a channel this framework has been uninstalled from can be installed
         * into again while it is still open: a registration left behind per install is one the
         * channel's own close promise carries until it closes, and nothing else would ever remove
         * it.
         */
        void releaseTheEventLoopWatch() {
            final GenericFutureListener<ChannelFuture> release = this.releaseTheWatchWhenTheChannelCloses;
            if (release != null) {
                this.releaseTheWatchWhenTheChannelCloses = null;
                this.channel.closeFuture().removeListener(release);
            }
            final BlockedLoopDetector.Watch watch = this.loopWatch;
            if (watch != null) {
                this.loopWatch = null;
                watch.release();
            }
        }

        /**
         * {@inheritDoc}
         *
         * <p>On the connection's own event loop the packet is encoded and written in this call,
         * after everything other threads handed over before it. From anywhere else the encode and
         * the write are put into this connection's queue and carried out by that loop in the order
         * the calls returned, and any {@link RuntimeException} they raise - a packet this phase and
         * direction registers nothing for, one whose encoded payload is longer than one frame can
         * carry, or a failure in the packet's own {@code write} or its codec - is reported through the
         * pipeline and closes the connection there rather than being thrown at a caller that has
         * already returned.
         *
         * @param packet the packet to write to the peer
         * @throws NullPointerException     if the packet is {@code null}
         * @throws IllegalArgumentException if the connection's protocol does not register this
         *                                  packet for the phase and direction in force when it is
         *                                  written, or if its encoded payload is longer than one frame
         *                                  can carry, and this call was made from the connection's own
         *                                  event loop
         * @throws IllegalStateException    if the install that is handing out this connection has
         *                                  not returned yet, so there is nothing to write through
         */
        @Override
        public void send(final @NotNull Packet<?> packet) {
            Objects.requireNonNull(packet, "packet");
            if (this.channel.eventLoop().inEventLoop()) {
                carryOutWhatWasHandedOver();
                sendNow(packet);
                return;
            }
            handOver(() -> sendNow(packet));
        }

        /**
         * {@inheritDoc}
         *
         * <p>On the connection's own event loop this is {@link #send(Packet)} followed by
         * {@link #requestPhase(PhaseId)}, both in this call. From anywhere else the two are put into
         * this connection's queue as one entry and carried out by the loop in one go, so no read of
         * the peer's bytes can fall between them: a peer that waits for the packet before it sends
         * its next one has that next one read in the phase being entered. A packet that cannot be
         * written leaves the phase where it was; either failure is reported through the pipeline and
         * closes the connection, as it does for the two calls on their own.
         *
         * @param last the packet to write in the phase being left
         * @param next the phase to move into once it has been written
         * @throws NullPointerException     if either argument is {@code null}
         * @throws IllegalArgumentException if the packet is not registered for the phase being left,
         *                                  or the transition is not declared, and this call was made
         *                                  from the connection's own event loop
         * @throws IllegalStateException    if the install that is handing out this connection has not
         *                                  returned yet
         */
        @Override
        public void sendAndRequestPhase(final @NotNull Packet<?> last, final @NotNull PhaseId next) {
            Objects.requireNonNull(last, "last");
            Objects.requireNonNull(next, "next");
            if (this.channel.eventLoop().inEventLoop()) {
                carryOutWhatWasHandedOver();
                sendNow(last);
                enterPhaseNow(next);
                return;
            }
            final MoveAskedFor told = keepBackWhatFollowsACallFor(next);
            handOver(() -> {
                boolean made = false;
                try {
                    sendNow(last);
                    enterPhaseNow(next);
                    made = true;
                } finally {
                    if (told != null) {
                        told.carriedOut(made);
                    }
                }
            }, told == null ? null : told.phaseSwitch());
        }

        /**
         * Puts something a thread that is not the event loop asked for into {@link #handedOver} and
         * asks the loop to carry it out.
         *
         * <p>The entry is in the queue before this returns, which is what places it ahead of any call
         * made on the loop afterwards. A loop that has been shut down will never carry it out, so
         * the entry is taken back out and discarded, exactly as a call made after close is.
         *
         * @param action what to carry out on the loop
         */
        private void handOver(final @NotNull Runnable action) {
            handOver(action, null);
        }

        /**
         * Does what {@link #handOver(Runnable)} does for a move the dispatcher was told of, and
         * counts that move off if the loop will never carry it out.
         *
         * @param action what to carry out on the loop
         * @param told   the switch that was told a move is coming, or {@code null} if none was
         */
        private void handOver(final @NotNull Runnable action, final @Nullable PhaseSwitch told) {
            this.handedOver.add(action);
            try {
                this.channel.eventLoop().execute(this::carryOutWhatWasHandedOver);
            } catch (final RejectedExecutionException loopIsGone) {
                if (this.handedOver.remove(action) && told != null) {
                    told.theMoveAskedForIsNotMade();
                }
            }
        }

        /**
         * Carries out everything other threads handed over and the loop has not carried out yet, in
         * the order it was handed over, on the event loop and from nowhere else.
         *
         * <p>The callers have long since returned, so a mistake in what one of them asked for has
         * nowhere to be thrown; {@link Connection#send(Packet)} and
         * {@link Connection#enterPhase(PhaseId)} answer that by closing the connection, and the
         * failure is announced first so that it is reported rather than swallowed. That holds for
         * every {@link Throwable}, not only for the {@link IllegalArgumentException} this class
         * raises itself: a packet whose own {@code write} throws is the same mistake made in a
         * different place, and an {@link OutOfMemoryError} while a packet is encoded is a write that
         * failed like any other. Whatever was handed over after the failing entry is discarded by the close,
         * as a call made after close is - also when a handler that is told of the failure calls
         * {@link #close()} itself, which is why nothing is carried out while the failure is being
         * announced.
         */
        private void carryOutWhatWasHandedOver() {
            if (this.announcingAFailure) {
                return;
            }
            Runnable action;
            while ((action = this.handedOver.poll()) != null) {
                final boolean wasCarryingOut = this.carryingOutAHandedOverCall;
                this.carryingOutAHandedOverCall = true;
                try {
                    action.run();
                } catch (final Throwable mistake) {
                    this.announcingAFailure = true;
                    try {
                        this.channel.pipeline().fireExceptionCaught(mistake);
                    } finally {
                        this.announcingAFailure = false;
                    }
                    if (mistake instanceof Error) {
                        // An error while a packet was encoded: the connection does not carry on past
                        // it, and nothing waits for writes before it.
                        closeAtOnce();
                    } else {
                        closeNow();
                    }
                } finally {
                    this.carryingOutAHandedOverCall = wasCarryingOut;
                }
            }
        }

        /**
         * Encodes one packet and writes it, on the event loop and from nowhere else.
         *
         * <p>{@link FrameEncoder} refuses a payload longer than the frame limit this connection was
         * installed with by failing the write's own promise rather than throwing out of the call that
         * made it - that is how a caller off the event loop reads the failure from a future rather
         * than from a {@code try} around a write it never made itself. On the event loop, though, the
         * write runs inline, so the promise this method's own {@code writeAndFlush} returns is already
         * done, one way or the other, by the time this method reads it back: a failure is rethrown
         * here so it reaches {@link #send(Packet)}'s caller synchronously when the call was made on
         * the event loop, and {@link #carryOutWhatWasHandedOver()}'s catch when it was not
         * - the same on-loop/off-loop split {@link Connection#send(Packet)} already documents for a
         * packet this phase does not register.
         *
         * <p>Every write that fails and is not thrown at the caller closes this connection, because a
         * packet that was not written is a gap in what the peer receives. A payload too long for one
         * frame is thrown as described above, as a packet this phase does not register is: nothing of
         * it reached the wire, and the caller is still there to decide. Any other failure - an
         * {@link OutOfMemoryError} while the packet is encoded, or a write whose promise fails, now
         * or once the bytes reach the socket - closes the channel at once, and a failure nobody is
         * called back with is announced through the pipeline first. A write that leaves more than
         * {@link #maxPendingWriteBytes} waiting for the peer closes the connection with
         * {@code AC4014}, see {@link #closeIfTooMuchIsWaiting()}.
         *
         * @param packet the packet to write
         * @throws IllegalArgumentException if this phase and direction registers no id for it, or if
         *                                  the encoded payload is longer than one frame can carry
         * @throws IllegalStateException    if the install has not wired the encoder in yet
         */
        private void sendNow(final @NotNull Packet<?> packet) {
            if (this.closing || this.detached || !this.channel.isOpen()) {
                return;
            }
            final PacketEncoder packetEncoder = this.encoder;
            if (packetEncoder == null) {
                throw new IllegalStateException("This connection has nothing to send through until the "
                        + "install that is building it has returned. A listener that means to speak first "
                        + "speaks from its first callback or from the caller, not from its constructor.");
            }
            final ByteBuf payload;
            try {
                payload = packetEncoder.encode(packet);
            } catch (final Error failure) {
                // A packet this phase does not register, or one whose own write throws, is the
                // calling code's mistake and leaves here as it is, nothing written for it yet. An
                // error is not a mistake of the caller's, and the connection does not carry on past it.
                // Handed over by another thread, it is announced first and the connection closed
                // then, by carryOutWhatWasHandedOver; called on the event loop, the caller gets it.
                if (!this.carryingOutAHandedOverCall) {
                    closeBecauseAWriteFailed(failure, false);
                }
                throw failure;
            }
            final ChannelFuture write = this.channel.writeAndFlush(payload);
            this.lastWrite = write;
            if (!write.isDone()) {
                write.addListener(this.closeIfTheWriteFailed);
            } else if (!write.isSuccess()) {
                final Throwable failure = write.cause();
                if (failure instanceof final IllegalArgumentException tooLongForOneFrame) {
                    // Refused before a byte reached the wire, and thrown at a caller who is still
                    // there to decide what follows, as a packet this phase does not register is.
                    throw tooLongForOneFrame;
                }
                closeBecauseAWriteFailed(failure, true);
                return;
            }
            closeIfTooMuchIsWaiting();
        }

        /**
         * Answers a write that finished after {@link #sendNow(Packet)} returned, as
         * {@link #closeIfTheWriteFailed} describes.
         *
         * @param write the write that finished
         */
        private void closeLaterIfTheWriteFailed(final @NotNull ChannelFuture write) {
            if (write.isSuccess()) {
                return;
            }
            final Throwable failure = write.cause();
            try {
                this.channel.eventLoop().execute(() -> closeBecauseAWriteFailed(failure, true));
            } catch (final RejectedExecutionException loopIsGone) {
                // A loop that has stopped has closed its channels; there is nothing left to close.
            }
        }

        /**
         * Closes this connection with {@code AC4014} if more bytes wait to be written to the peer
         * than {@link #maxPendingWriteBytes} allows.
         *
         * <p>Bytes wait when the peer reads more slowly than this end writes, or not at all, and every
         * packet sent afterwards adds to them. Netty keeps them for as long as the channel is open,
         * so without a bound a peer that stops reading holds as much memory as the application sends
         * it. The connection is closed at once rather than gracefully: what waits is waiting
         * precisely because the peer does not take it, so a close that waited for it to leave would
         * wait the whole of its bound for nothing.
         *
         * <p>The count is Netty's own, the bytes in the channel's outbound buffer after the write
         * just made was flushed, so it is what the socket could not take rather than everything that
         * was ever sent.
         */
        private void closeIfTooMuchIsWaiting() {
            final ChannelOutboundBuffer waiting = this.channel.unsafe().outboundBuffer();
            if (waiting == null || this.closing) {
                return;
            }
            final long waitingBytes = waiting.totalPendingWriteBytes();
            if (waitingBytes <= this.maxPendingWriteBytes) {
                return;
            }
            announce(new ProtocolViolationException(Diagnostics.PENDING_WRITES_ABOVE_LIMIT,
                    waitingBytes + " bytes wait to be written to the peer, more than the "
                            + this.maxPendingWriteBytes + " this connection allows, because the peer "
                            + "reads more slowly than it is written to. The connection is closed and "
                            + "what was waiting is discarded."));
            closeAtOnce();
        }

        /**
         * Closes this connection at once over a write that failed, unless it has already ended.
         *
         * <p>A channel that is no longer open has ended already, and a write failing because of that
         * is part of the ending rather than news: it is neither announced nor closed again.
         *
         * @param failure  why the write failed
         * @param announce whether to announce the failure through the pipeline, which is wanted
         *                 wherever no caller is about to be handed it as an exception
         */
        private void closeBecauseAWriteFailed(final @NotNull Throwable failure, final boolean announce) {
            if (!this.channel.isOpen()) {
                return;
            }
            if (announce && !this.closing) {
                announce(failure);
            }
            closeAtOnce();
        }

        /**
         * Announces a failure through the pipeline, keeping
         * {@link #carryOutWhatWasHandedOver()} from carrying anything out while a handler told of it
         * calls back into this connection.
         *
         * @param failure what to announce
         */
        private void announce(final @NotNull Throwable failure) {
            final boolean wasAnnouncing = this.announcingAFailure;
            this.announcingAFailure = true;
            try {
                this.channel.pipeline().fireExceptionCaught(failure);
            } finally {
                this.announcingAFailure = wasAnnouncing;
            }
        }

        /**
         * Closes the channel without waiting for anything still waiting to be written, and stops
         * delivering packets to listeners, as {@link #closeNow()} does.
         */
        private void closeAtOnce() {
            this.closing = true;
            final PhaseSwitch mechanism = this.phaseSwitch;
            if (mechanism != null) {
                mechanism.stopDelivering();
            }
            this.channel.close();
        }

        /**
         * {@inheritDoc}
         *
         * <p>{@code false} once this connection has ended, while more bytes wait to be written to the
         * peer than the channel's write buffer high water mark allows (Netty's own writability,
         * {@link io.netty.channel.ChannelOption#WRITE_BUFFER_WATER_MARK}, 64 KiB unless the
         * application set another), and while more than half of the limit this connection was
         * installed with is waiting.
         *
         * @return whether a packet sent now is expected to leave without waiting behind earlier ones
         */
        @Override
        public boolean isWritable() {
            if (!this.channel.isOpen() || !this.channel.isWritable()) {
                return false;
            }
            final ChannelOutboundBuffer waiting = this.channel.unsafe().outboundBuffer();
            return waiting != null && waiting.totalPendingWriteBytes() <= this.maxPendingWriteBytes / 2;
        }

        /**
         * {@inheritDoc}
         *
         * @return the phase in force when this was called
         */
        @Override
        public @NotNull PhaseId phase() {
            return this.phase;
        }

        /**
         * {@inheritDoc}
         *
         * <p>On the connection's own event loop all three copies of the phase move in this call,
         * before it returns, which is what leaves the next frame of the same socket read to be
         * decoded against the phase being entered. From anywhere else the change is put into this
         * connection's queue and carried out by that loop in the order the calls returned, and a
         * transition the protocol
         * does not declare - or one into a phase requiring an encrypted channel while nothing is
         * protecting this one, which is {@code AC3004} - is reported through the pipeline and closes
         * the connection there rather than being thrown at a caller that has already returned.
         *
         * <p>Asked for from the thread this connection's offloaded packets are handled on, it is
         * refused with {@code AC4012} and thrown there, before anything is handed to any loop. That
         * thread is where a listener of a phase declaring
         * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} runs, and
         * the loop does not wait for such a listener: the frames behind its packet are decoded while
         * it works, so which phase they are read against is settled before it returns and a move
         * made from there would ask for a decision already taken. Thrown rather than announced,
         * because unlike every other off-loop caller this one has not returned - it is inside the
         * call this refusal belongs to.
         *
         * @param newPhase the phase to move into
         * @throws NullPointerException     if the phase is {@code null}
         * @throws IllegalArgumentException if this connection's protocol declares no transition from
         *                                  the phase it is in to the given one, only when this call
         *                                  was made from the connection's own event loop
         * @throws de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException
         *                                  {@code AC3004}, if that phase requires an encrypted
         *                                  channel and nothing in this connection's pipeline is
         *                                  protecting it, only when this call was made from the
         *                                  connection's own event loop; or {@code AC4012}, whatever
         *                                  phase is named, if this call was made from the thread
         *                                  this connection's offloaded packets are handled on
         * @throws IllegalStateException    if the install that is handing out this connection has not
         *                                  returned yet, so there is nothing to move it with
         */
        @Override
        public void enterPhase(final @NotNull PhaseId newPhase) {
            Objects.requireNonNull(newPhase, "newPhase");
            refuseAMoveAskedForFromTheOffloadThread();
            requestPhase(newPhase);
        }

        /**
         * {@inheritDoc}
         *
         * <p>The same move {@link #enterPhase(PhaseId)} makes, without the one refusal that method
         * carries, which is what makes this the way out of an offloaded phase. A listener handling a
         * packet on this connection's offload thread reaches its event loop through here and nowhere
         * else: everything else this interface offers such a listener either refuses the move or is
         * a thread of the application's own, which is the shape this method exists to replace.
         *
         * <p>Made on the loop if that is where the caller already is, so a listener of an inline
         * phase calling this gets exactly what {@link #enterPhase(PhaseId)} would give it, position
         * in the stream included. From anywhere else the move is put into this connection's queue and
         * takes effect when the loop reaches it, and a loop that has stopped discards it the way a
         * send after close is discarded.
         *
         * @param newPhase the phase to move into
         * @throws NullPointerException     if the phase is {@code null}
         * @throws IllegalArgumentException if this connection's protocol declares no transition from
         *                                  the phase it is in to the given one, only when this call
         *                                  was made from the connection's own event loop
         * @throws de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException
         *                                  {@code AC3004}, if that phase requires an encrypted
         *                                  channel and nothing in this connection's pipeline is
         *                                  protecting it, only when this call was made from the
         *                                  connection's own event loop
         * @throws IllegalStateException    if the install that is handing out this connection has not
         *                                  returned yet, so there is nothing to move it with
         */
        @Override
        public void requestPhase(final @NotNull PhaseId newPhase) {
            Objects.requireNonNull(newPhase, "newPhase");
            if (this.channel.eventLoop().inEventLoop()) {
                carryOutWhatWasHandedOver();
                enterPhaseNow(newPhase);
                return;
            }
            final MoveAskedFor told = keepBackWhatFollowsACallFor(newPhase);
            handOver(() -> {
                boolean made = false;
                try {
                    enterPhaseNow(newPhase);
                    made = true;
                } finally {
                    if (told != null) {
                        told.carriedOut(made);
                    }
                }
            }, told == null ? null : told.phaseSwitch());
        }

        /**
         * Before a thread that is not the event loop asks for a phase that holds frames back: keeps
         * what the peer sent behind this moment from a listener of the phase being left, until the
         * event loop has made the move.
         *
         * <p>The move, and a handover queued after it, are carried out on the event loop, later.
         * Without this, packets that already wait for the offload thread would be handed to the
         * listener of the phase being left as soon as the listener that is running there returns, and
         * a frame the event loop reads meanwhile would be handed to a listener on the event loop, in
         * the clear and ahead of the handover. So the backlog is suspended, which keeps the offload
         * thread from taking a further packet, and the dispatcher is told, which keeps the event loop
         * from passing a further frame to a listener of its own. Both are in force before this
         * returns, whichever thread calls: the listener of the packet the move is asked for, on the
         * offload thread, or any other thread, also one a listener waits for.
         *
         * <p>A packet whose listener another thread's call overtakes - one the offload thread took, or
         * a frame the event loop passed on, before this call - was handled before the move was asked
         * for.
         *
         * <p>Once both are in force, the call also notes whether a listener call of this connection
         * is running. Only then is the move asked for behind the packet of that call, before anything
         * the peer sent after it was handled, and only then does a handover queued behind the move
         * count as bound to that packet. A move asked for while no listener call runs still holds
         * back what follows it, but binds no handover: whatever the peer sent behind the last packet
         * has been handled in the clear by then.
         *
         * @param next the phase asked for
         * @return the move that the switch was told of and that must be reported when it was carried
         *         out, or {@code null} if the phase asked for holds nothing back or this connection is
         *         not built yet
         */
        private @Nullable MoveAskedFor keepBackWhatFollowsACallFor(final @NotNull PhaseId next) {
            final PhaseSwitch mechanism = this.phaseSwitch;
            if (mechanism == null || !PacketDispatcher.holdsFramesBackIn(this.protocol, next)) {
                return null;
            }
            mechanism.aMoveWasAskedFor();
            final OrderedOffloadDispatcher.Backlog waiting = this.backlog;
            if (waiting != null) {
                waiting.suspend();
                if (!this.channel.isOpen()) {
                    // Closed underneath: nothing will make the move, and the end of the connection
                    // may already have been handled on the event loop, so nothing would take the
                    // suspension away. A channel is closed before that end is announced, so either
                    // this sees it closed or the event loop sees the suspension.
                    waiting.resume();
                }
            }
            // Asked only now that nothing behind this moment reaches a listener: a call running now
            // is one whose packet nothing has followed to a listener yet.
            return new MoveAskedFor(mechanism, mechanism.isAListenerCallInProgress());
        }

        /**
         * A move into a phase that holds frames back that a thread other than the event loop asked
         * for, and whether it was asked for during a listener call of this connection.
         *
         * @param phaseSwitch         the switch that was told the move is coming
         * @param duringAListenerCall whether a listener call of this connection was running once
         *                            what follows the request was held back
         */
        private record MoveAskedFor(@NotNull PhaseSwitch phaseSwitch, boolean duringAListenerCall) {

            /**
             * Tells the switch, on the event loop, that the move has been made or declined. Only a
             * move that was made and asked for during a listener call binds a handover queued
             * behind it.
             *
             * @param made whether the move was made
             */
            void carriedOut(final boolean made) {
                this.phaseSwitch.theMoveAskedForWasCarriedOut(made && this.duringAListenerCall);
            }
        }

        /**
         * Refuses a phase change asked for by a listener that is handling one of this connection's
         * packets off the event loop.
         *
         * <p>The whole of the check is which thread is asking. This connection's offloaded packets
         * go to one thread and are handled there one at a time, so a call arriving on that thread is
         * a call made from inside a listener of one of this connection's offloaded phases - which is
         * the one place the answer has to be no, because that listener is inside the call this
         * refusal belongs to and can still be told.
         *
         * <p>What this check is not is a guarantee that every other caller has a position in the
         * incoming stream. The connection's own loop and a listener of an inline phase running on it
         * do. An application's own thread does not: it hands the move to the loop, packets that
         * arrive in the meantime are read against the phase being left, and if this connection has
         * packets queued on its offload thread they are handled after packets of the phase being
         * entered. That is the same weaker promise {@link Connection#requestPhase(PhaseId)} makes
         * and it is stated on both, because a rule that refused one caller and said nothing about
         * the other would read as though the other were safe.
         *
         * <p>Asked before anything else, including before the discard a closing or already-closed
         * connection gets: which thread the call was made from is a property of the code that made
         * it rather than of the connection it was made against, so it is the same mistake whatever
         * state the connection is in, and a mistake reported only when a peer's timing suits is one
         * nobody fixes.
         *
         * <p>One connection sharing its thread with another is the case this cannot tell apart, and
         * it is refused too: a listener of a second connection pinned to the same thread that asks
         * this connection to move is told no. Which connections share a thread is the pool's
         * round-robin choice, so that refusal is not a property of either protocol and the co-tenant
         * may be in an inline phase of its own; it is stated here rather than left to be met on a
         * machine with a different processor count. Both connections' packets are handled by that
         * one thread either way, so the move belongs on the loop that owns the connection rather
         * than on a thread that is holding a packet of it up, and
         * {@link Connection#requestPhase(PhaseId)} is what puts it there - for the co-tenant as much
         * as for a listener of this connection's own.
         *
         * <p>A connection installed once this instance's pool had already stopped, or raced its
         * stopping and lost, has no offload thread of its own at all: {@link #offload} is
         * {@code null} for it, and {@link #install(Channel, ListenerFactory)}'s own documentation
         * says its offloaded phases are handled inline instead, on this connection's own event loop.
         * Which thread is asking cannot tell that case apart from every other caller already on the
         * loop, because there is no second thread here for it to be told apart by - so this checks
         * the phase instead whenever there is no offload thread to check the caller against: a call
         * made from this connection's own event loop while {@link #phase} is one the protocol
         * declared {@link DispatchMode#ORDERED_OFFLOAD} is refused the same way, because that phase's
         * listener is exactly what is running there in this connection's case. Which of the two
         * checks applies is decided once, by whether {@link #offload} is {@code null}, so which
         * connection lost the race for a pool thread is not something a caller catching this
         * refusal can tell from its own behavior - the one thing {@link #offload} being {@code null}
         * changes here is which thread that behavior is checked against.
         *
         * @throws PhaseBoundaryRefusedException {@code AC4012}, if the calling thread is the one this
         *                                       connection's offloaded packets are handled on, or, for
         *                                       a connection with no offload thread of its own, if the
         *                                       calling thread is this connection's own event loop and
         *                                       the phase it is in declared
         *                                       {@link DispatchMode#ORDERED_OFFLOAD}
         */
        private void refuseAMoveAskedForFromTheOffloadThread() {
            final EventExecutor offloadThread = this.offload;
            if (offloadThread != null) {
                if (!offloadThread.inEventLoop()) {
                    return;
                }
            } else {
                final boolean thisPhaseIsOffloaded =
                        this.protocol.attributes(this.phase).dispatchMode() == DispatchMode.ORDERED_OFFLOAD;
                if (!thisPhaseIsOffloaded || !this.channel.eventLoop().inEventLoop()) {
                    return;
                }
            }
            throw new PhaseBoundaryRefusedException(Diagnostics.PHASE_CHANGE_FROM_AN_OFFLOADED_LISTENER,
                    Diagnostics.PHASE_CHANGE_FROM_AN_OFFLOADED_LISTENER.id()
                            + ": a listener handling a packet of a phase declared ORDERED_OFFLOAD "
                            + "asked this connection to enter another phase, and the connection is "
                            + "left in \"" + this.phase.name() + "\". The event loop does not wait "
                            + "for such a listener, so the frames behind this packet have already "
                            + "been read against the phase it is in. Call requestPhase to have the "
                            + "event loop make the move, accepting that it falls where the loop "
                            + "reaches it rather than immediately after this packet; or, where the "
                            + "move has to fall exactly there, make it from a listener of a phase "
                            + "the event loop handles - a phase with waiting to do and a move to "
                            + "make afterwards is two phases, the offloaded one that waits and "
                            + "answers, and an inline one whose listener moves the connection on.");
        }

        /**
         * Moves all three copies of this connection's phase, on the event loop and from nowhere else.
         *
         * <p>A connection that is closing, detached or already closed is left where it is rather than
         * moved: a phase change is bound to the position in the stream of the packet that caused it,
         * and a connection with no next packet has no such position left. That is the discard rule
         * {@link Connection} states for a send after close, applied to the same three conditions
         * {@link #sendNow(Packet)} reads. A fourth condition that reaches the same discard - the
         * dispatcher having already ended this connection over something its inbound side could not
         * carry on from, which can be true while all three conditions checked here are still false,
         * since closing a channel is not instantaneous - is checked one level down, inside
         * {@link PhaseSwitch#enterPhase(PhaseId)} itself, because that is the only object here that
         * holds the dispatcher.
         *
         * @param newPhase the phase to move into
         * @throws IllegalArgumentException if the protocol declares no transition from the phase this
         *                                  connection is in to that one
         * @throws de.splatgames.aether.connex.api.diagnostic.PhaseBoundaryRefusedException if that
         *                                  phase requires an encrypted channel and nothing in this
         *                                  connection's pipeline is protecting it
         * @throws IllegalStateException    if the install has not wired the mechanism in yet
         */
        private void enterPhaseNow(final @NotNull PhaseId newPhase) {
            if (this.closing || this.detached || !this.channel.isOpen()) {
                return;
            }
            final PhaseSwitch mechanism = this.phaseSwitch;
            if (mechanism == null) {
                throw new IllegalStateException("This connection cannot be moved into another phase until "
                        + "the install that is building it has returned. A listener that means to move the "
                        + "connection on does it from a callback, not from its constructor.");
            }
            mechanism.enterPhase(newPhase);
        }

        /**
         * {@inheritDoc}
         *
         * @return this connection's attributes, the same instance on every call
         */
        @Override
        public @NotNull ConnectionAttributes attributes() {
            return this.attributes;
        }

        /**
         * {@inheritDoc}
         *
         * @return the peer's address, read once while the channel was connected
         */
        @Override
        public @NotNull SocketAddress remoteAddress() {
            return this.remoteAddress;
        }

        /**
         * {@inheritDoc}
         *
         * <p>The close is ordered against sends and phase changes like they are against each other:
         * on the connection's own event loop it is made after everything other threads handed over
         * before it, and from anywhere else it is put into the same queue. It then waits up to two
         * seconds for the writes already handed to {@link #send(Packet)} to leave; if they did not,
         * the channel is closed. If they did, the output of a socket is shut down, what the peer
         * still sends is read and discarded, and the channel is closed once the peer has closed its
         * side or after two more seconds, whichever comes first - closing a socket with unread bytes
         * of the peer would reset the connection and could make the peer's system throw away the
         * last packets this end sent.
         *
         * <p>Packets of an offloaded phase that wait for their listener are skipped from the moment
         * of this call, on whichever thread it is made, unless their phase declared delivery after
         * close; a listener call already running finishes.
         */
        @Override
        public void close() {
            // Packets still waiting for an offloaded listener are skipped from here on, also when
            // this is called on the offload thread by the listener of the packet before them.
            final OrderedOffloadDispatcher.Backlog waiting = this.backlog;
            if (waiting != null) {
                waiting.end();
            }
            final EventLoop loop = this.channel.eventLoop();
            if (loop.inEventLoop()) {
                carryOutWhatWasHandedOver();
                closeNow();
                return;
            }
            final Runnable closing = this::closeNow;
            this.handedOver.add(closing);
            try {
                loop.execute(this::carryOutWhatWasHandedOver);
            } catch (final RejectedExecutionException loopIsGone) {
                // Nothing is left to drain through a loop that has stopped running tasks, so the
                // wait would be a wait for nothing.
                this.handedOver.remove(closing);
                this.channel.close();
            }
        }

        /**
         * Closes the channel once the writes already made have left, or once the bound has elapsed.
         *
         * <p>Netty's own close fails every write it finds unflushed rather than waiting for it, so a
         * bare close here would discard the goodbye packet the caller sent one line earlier. Waiting
         * on the most recent write is enough: writes on one channel leave in the order they were
         * made, so the one before it has left by the time it has. A write that has not left within
         * the bound is given up on and the channel closed outright: a peer that does not read would
         * not read the rest either.
         */
        private void closeNow() {
            if (this.closing) {
                return;
            }
            this.closing = true;
            // No packet reaches a listener once the application has closed, also not the ones the
            // same read carried behind the packet whose listener closed.
            final PhaseSwitch mechanism = this.phaseSwitch;
            if (mechanism != null) {
                mechanism.stopDelivering();
            }
            final ChannelFuture pending = this.lastWrite;
            if (pending == null || pending.isDone()) {
                closeAfterTheLastWrite();
                return;
            }
            final ScheduledFuture<?> deadline = this.channel.eventLoop().schedule(
                    () -> {
                        this.channel.close();
                    },
                    WRITE_DRAIN_MILLIS, TimeUnit.MILLISECONDS);
            pending.addListener(written -> {
                if (deadline.cancel(false)) {
                    closeAfterTheLastWrite();
                }
            });
        }

        /**
         * Closes the channel once everything this end wrote has left, without making the peer's
         * system throw any of it away.
         *
         * <p>A channel that is not a socket with two directions, one that is no longer active, and one
         * whose peer has already ended its side has nothing to wait for and is closed at once.
         * Otherwise see {@link #shutDownTheOutputAndWaitForThePeer(DuplexChannel)}.
         */
        private void closeAfterTheLastWrite() {
            if (!(this.channel instanceof final DuplexChannel duplex) || !duplex.isActive()
                    || duplex.isInputShutdown() || duplex.isOutputShutdown()) {
                this.channel.close();
                return;
            }
            shutDownTheOutputAndWaitForThePeer(duplex);
        }

        /**
         * Tells the peer that nothing more is coming, discards what it still sends, and closes the
         * channel once the peer has closed its side or once {@link #PEER_CLOSE_MILLIS} has elapsed.
         *
         * <p>A TLS session is ended with its close_notify before the output is shut down, so that a
         * peer reading through TLS sees a proper end rather than a truncated stream. What the peer
         * sends from now on is released at the head of the pipeline, before any decoder: this
         * connection has been closed by its own side, so nothing of it is handed to a listener any
         * more, and an error reading it - a reset among them - is part of the ending rather than
         * something to report. Reading is switched on, because a channel that does not read never
         * sees the peer's end.
         *
         * @param duplex this connection's channel, as a socket whose output can be shut down alone
         */
        private void shutDownTheOutputAndWaitForThePeer(final @NotNull DuplexChannel duplex) {
            final ScheduledFuture<?> limit = duplex.eventLoop().schedule(
                    () -> {
                        duplex.close();
                    },
                    PEER_CLOSE_MILLIS, TimeUnit.MILLISECONDS);
            duplex.closeFuture().addListener(closed -> limit.cancel(false));
            duplex.pipeline().addFirst(PipelineSlots.CLOSING, new DiscardWhileClosing());
            duplex.config().setAutoRead(true);
            final SslHandler tls = duplex.pipeline().get(SslHandler.class);
            if (tls == null) {
                shutDownTheOutput(duplex);
            } else {
                tls.closeOutbound().addListener(notified -> shutDownTheOutput(duplex));
            }
        }

        /**
         * Shuts down the output of a socket, and closes it outright if that fails.
         *
         * @param duplex the socket whose output to shut down
         */
        private static void shutDownTheOutput(final @NotNull DuplexChannel duplex) {
            duplex.shutdownOutput().addListener(shutDown -> {
                if (!shutDown.isSuccess()) {
                    duplex.close();
                }
            });
        }

        /**
         * {@inheritDoc}
         *
         * <p>A listener is registered against the channel's own close promise, which completes
         * exactly once however the connection ended and notifies in the order listeners were added.
         * A registration arriving after that promise has already completed runs on the calling
         * thread before this method returns, which is what the interface asks for and what the
         * promise on its own would not do.
         *
         * <p>A registration made while this connection is still being built - {@link #encoder} not
         * yet wired in by {@link ConnexChannel#install(Channel, ListenerFactory)} - is also remembered
         * so that a failed install can undo it; see
         * {@link #unregisterCloseListenersAddedBeforeThisConnectionWasWired()}.
         *
         * @param listener what to run when this connection ends
         * @throws NullPointerException if the listener is {@code null}
         */
        @Override
        public void onClose(final @NotNull CloseListener listener) {
            Objects.requireNonNull(listener, "listener");
            final ChannelFuture ended = this.channel.closeFuture();
            if (ended.isDone()) {
                listener.onClose(this);
                return;
            }
            final GenericFutureListener<ChannelFuture> forwarding = closed -> listener.onClose(this);
            ended.addListener(forwarding);
            if (this.encoder == null) {
                this.closeListenersAddedWhileNotYetWired.add(forwarding);
            }
        }

        /**
         * Returns a summary naming the peer and the phase in force when this was called.
         *
         * @return a description for a log line rather than for parsing
         */
        @Override
        public @NotNull String toString() {
            return summaryOf(this.phase);
        }

        /**
         * {@inheritDoc}
         *
         * <p>What the four parts are, in what order they render and what each of them means is on
         * {@link ConnexChannel#describe(Connection)}, which is the call a user reaches this one
         * through, along with the two-part shape rendered for a phase this connection's own protocol
         * does not declare.
         *
         * <p>The phase is read once, into a local, so the headline and the lines beneath it name one
         * phase rather than two either side of a change made on the event loop while this was being
         * assembled somewhere else. Nothing else read here can move: the protocol is frozen before
         * any connection exists, and so is what each of its phases declares. Nothing the event loop
         * writes - the encoder, the phase switch, whether this connection has been detached - is
         * read here at all, which is what makes the call safe from any thread.
         *
         * <p>{@link ConnexChannel#recordPhase(Connection, PhaseId)} is package-private and documented
         * as checking nothing, so this connection's own copy of its phase can, in principle, name a
         * phase this connection's protocol never declared. Reading that phase's attributes off the
         * protocol would throw {@link IllegalArgumentException} for exactly that state, which this
         * method does not let happen: a phase the protocol does not declare is named in words instead,
         * the same way an unknown connection is named in
         * {@link ConnexChannel#describe(Connection)}'s foreign-connection branch.
         *
         * @return this connection in full, with no trailing line separator
         */
        @Override
        public @NotNull String describe() {
            final PhaseId current = this.phase;
            final Describable.Description description = Describable.Description.of(summaryOf(current));
            if (!this.protocol.phases().contains(current)) {
                // A diagnostic does not throw on the path somebody takes when things have already
                // gone wrong: Protocol.attributes(PhaseId) would throw IllegalArgumentException for
                // exactly this phase, so it is never called for it.
                description.entry("this connection is in phase \"" + current.name() + "\", which this "
                        + "connection's protocol does not declare, so the security level that phase "
                        + "requires and its dispatch mode are not known here");
                return description.render();
            }
            final PhaseAttributes declared = this.protocol.attributes(current);
            description
                    .entry("in phase \"" + current.name() + "\", which declares " + declared)
                    .detail("the security level, " + declared.securityLevel() + ", is what this "
                            + "phase requires of the channel it speaks over rather than a reading "
                            + "of this one: nothing here observes whether this connection is "
                            + "encrypted")
                    .detail("the dispatch mode, " + declared.dispatchMode() + ", is where this "
                            + "phase declares its packets are handled once they have been decoded");
            // The one place a connection can differ from what its protocol declared. install()
            // degrades to inline delivery when it arrives while the offload pool is stopping, which
            // is right for that connection - it is the framework's own childHandler that lost the
            // race, not an application calling out of sequence - but it leaves this connection
            // indistinguishable from a healthy one, running listeners on the loop that a protocol
            // declared offloaded precisely so they would not. An operator watching a loop being
            // blocked has the detector's report and no way to tell which connections it applies to,
            // unless this says so. Nothing is added for a connection that was not degraded, so the
            // line's presence is the whole signal.
            if (declared.dispatchMode() == DispatchMode.ORDERED_OFFLOAD && this.offload == null) {
                description.detail("this connection has no offload thread, so packets of this phase "
                        + "are handled on its own event loop rather than off it: it was installed "
                        + "while the pool was being stopped, and a listener written to block blocks "
                        + "that loop here");
            }
            return description.render();
        }

        /**
         * Builds the one line that says what this connection is, naming the given phase.
         *
         * <p>One spelling of that summary, so that {@link #toString()} and the first line of
         * {@link #describe()} cannot drift apart, and so that a description which read the phase
         * once renders its headline against the phase it read rather than against a second read of
         * it.
         *
         * <p>The peer's address is made safe for one line by {@link ConnexChannel#sanitizedPeerAddress}:
         * it is made by whatever channel implementation the application handed over, a description
         * refuses a part carrying a line terminator, and a control character in it or an unbounded
         * length are each their own kind of trouble for a log line - neither of which this method's
         * caller has to reason about again. Reading the address's own {@code toString()} is also not
         * let throw out of a diagnostic: a {@link SocketAddress} implementation this framework did not
         * write is exactly as free to misbehave there as a peer is to misbehave in what it sends, and
         * this call is on the path somebody takes when something has already gone wrong.
         *
         * @param currentPhase the phase to name, already read by whichever caller is rendering
         * @return the summary line, naming the peer and that phase
         */
        private @NotNull String summaryOf(final @NotNull PhaseId currentPhase) {
            return "Connection[peer=" + sanitizedPeerAddress(addressText())
                    + ", phase=" + currentPhase.name() + "]";
        }

        /**
         * Returns the peer's address as text, without letting a misbehaving
         * {@link SocketAddress#toString()} escape a diagnostic.
         *
         * @return the address's own text, or a fixed placeholder naming what went wrong reading it
         */
        private @NotNull String addressText() {
            try {
                return String.valueOf(this.remoteAddress);
            } catch (final RuntimeException addressToStringFailed) {
                return "<address unavailable: " + addressToStringFailed.getClass().getName() + ">";
            }
        }

        /**
         * Releases everything the peer sends after this end has closed its own side, and closes the
         * channel once the peer has ended its side too.
         *
         * <p>Put at the head of the pipeline by
         * {@link #shutDownTheOutputAndWaitForThePeer(DuplexChannel)}, so that nothing behind it -
         * a TLS handler, the framing layer, the listeners - sees another byte. With half-closure off,
         * which is Netty's default, the channel closes by itself when the peer's end arrives; with
         * it on, that end arrives here as an event and is answered by closing.
         *
         * @author Erik Pförtner
         * @since 0.1.1
         */
        private static final class DiscardWhileClosing extends ChannelInboundHandlerAdapter {

            /**
             * Releases one read without passing it on.
             *
             * @param ctx     this handler's context
             * @param message what the peer sent
             */
            @Override
            public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object message) {
                ReferenceCountUtil.release(message);
            }

            /**
             * Swallows the end of a read, because nothing behind this handler was given one.
             *
             * @param ctx this handler's context
             */
            @Override
            public void channelReadComplete(final @NotNull ChannelHandlerContext ctx) {
                // Nothing behind this handler was handed a read, so it is told of no end of one.
            }

            /**
             * Closes the channel once the peer has ended its side, and passes every other event on.
             *
             * @param ctx   this handler's context
             * @param event the event
             */
            @Override
            public void userEventTriggered(final @NotNull ChannelHandlerContext ctx, final @NotNull Object event) {
                if (event instanceof ChannelInputShutdownEvent) {
                    ctx.close();
                    return;
                }
                ctx.fireUserEventTriggered(event);
            }

            /**
             * Closes the channel on an error of the socket while reading what the peer sent, which
             * this end no longer wants, without reporting it, and passes every other failure on.
             *
             * @param ctx   this handler's context
             * @param cause what went wrong
             */
            @Override
            public void exceptionCaught(final @NotNull ChannelHandlerContext ctx, final @NotNull Throwable cause) {
                if (cause instanceof IOException) {
                    ctx.close();
                    return;
                }
                ctx.fireExceptionCaught(cause);
            }
        }
    }
}
