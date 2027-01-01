package de.splatgames.aether.connex.core.internal;

import io.netty.channel.Channel;
import io.netty.util.Attribute;
import io.netty.util.AttributeKey;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import io.netty.util.concurrent.DefaultThreadFactory;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.EventExecutorGroup;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.ImmediateEventExecutor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Iterator;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceFieldUpdater;

/**
 * The pool a phase declared
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} runs on, and the one
 * thread out of it a connection keeps for its whole life.
 *
 * <p>Call {@link #forConnection()} once when a connection appears, hold what it returns for as long
 * as that connection lives, and hand every piece of that connection's offloaded work to it. One
 * connection then has one thread, so the work handed to that thread runs one task at a time and in
 * the order it was handed over, while other connections are handled at the same time on the other
 * threads of the pool. That is the whole of the ordering guarantee, and it is a guarantee about a
 * connection rather than about the pool: nothing here says anything about the order two different
 * connections are served in.
 *
 * <p>Read that guarantee as being about this executor and not about a connection's packets in
 * general, because the two are the same thing only while every packet takes this route. A packet of
 * a phase declared
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#EVENT_LOOP} never comes here at all:
 * it is handled on the loop that read it, ahead of whatever is still queued here. So a connection
 * whose dispatch mode changes while packets are queued can have a later packet handled before an
 * earlier one - ordering is per connection within one dispatch mode, and
 * {@link PacketDispatcher}'s own documentation says what that costs and when it can happen.
 *
 * <h2>Netty provides the ordering; this class provides the pinning</h2>
 *
 * <p>Stated plainly because the class name promises more than it does. Each thread of the pool is a
 * {@code DefaultEventExecutor}, which Netty documents as executing every submitted task in a serial
 * fashion - a single thread taking one task at a time off a FIFO queue. So the ordering is Netty's,
 * this class implements none of it, and there is no queue that orders anything, no sequence number
 * and no reordering buffer anywhere below.
 *
 * <p>What is left is the part Netty does not settle: which of the pool's children a given
 * connection's work goes to, and that it goes to the same one every time. That choice is made once
 * per connection by whoever asks for a thread, and it is that caller's to remember - which is what
 * the next section is about.
 *
 * <p>Nothing here is handed to a {@code ChannelPipeline}. An executor given to
 * {@code ChannelPipeline.addLast} moves the handler itself off the event loop, and
 * {@link PacketDispatcher} is a handler whose own state is written on one loop and nowhere else. The
 * executor is handed to that dispatcher as a constructor argument instead, so what crosses onto this
 * thread is one decoded packet and never the handler that decoded it.
 *
 * <h2>Who remembers the choice</h2>
 *
 * <p>A connection that enters an offload phase, leaves it, and later enters another one has to keep
 * the thread its earlier work was queued on. Work already queued on a first thread and new work
 * queued on a second could run in either order, and two packets that arrived in order could then be
 * handled out of it. Neither overload below can prevent that on its own, so the memoisation belongs
 * to the caller: {@link de.splatgames.aether.connex.ConnexChannel} records the executor it chose on
 * the channel, beside the instance whose pool it came from, and reads it back on every later install
 * into that channel.
 *
 * <p>{@link #forConnection()} is what that caller uses, and it hands out the next thread in turn
 * every time it is asked. {@link #forConnection(Channel)} does the remembering itself instead, on
 * the channel and beside the instance that made the choice, so what one pool recorded is read back
 * by that pool alone: a channel already carrying another pool's thread is given a thread of this
 * pool's own rather than one this pool neither drains nor stops.
 *
 * <p>What a channel carries is a chain of records, one per pool that has ever asked for that
 * channel, each linked to the record of whichever pool asked before it. Two pools sharing a channel
 * therefore each keep their own pinning rather than the later asker displacing the earlier one:
 * every caller is answered out of its own pool, on every call, for as long as the channel lives. A
 * caller that holds two pools and needs both pinnings gets them from this overload directly;
 * {@code ConnexChannel} still keys its own memoisation on {@link #forConnection()} instead, because
 * that is the overload production actually calls.
 *
 * <h2>What is reachable from what comes back, and what is not</h2>
 *
 * <p>The threads are created here rather than accepted from a caller, and that is a safety property
 * rather than a convenience. An {@code EventExecutorGroup} is an interface, and Netty ships an
 * implementation of it - {@code UnorderedThreadPoolEventExecutor} - whose own documentation says it
 * makes no guarantee about the order submitted tasks run in. A constructor taking a group would
 * accept that one, and a phase declared
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} would then be
 * offloaded without being ordered, which is precisely the mode this framework refuses to publish.
 * The unordered case is unreachable here because there is no argument through which it could arrive.
 *
 * <p>That closes the door on supplying an unordered pool; it does not close the door on retrieving
 * this one. {@code EventExecutor} extends {@code EventExecutorGroup} in the Netty version this
 * project pins, so a caller holding what {@link #forConnection()} returned can reach
 * {@code parent()}, {@code iterator()} and {@code shutdownNow()} - the whole pool every other
 * connection shares, reachable from the one thread a single connection was handed. Narrowing the
 * return type to {@code java.util.concurrent.Executor} would close that retrieval path and open a
 * worse one: that interface is the one type {@link PacketDispatcher} may not name, because it is on
 * the lookup path whose architecture rule bans a dependency on {@code java.util.concurrent}
 * outright, and the dispatcher is where this executor is actually handed to. The two interfaces
 * spell the one call this class is used for identically, so the only thing a narrower type would
 * change is which package appears in a class file that may not name it. The type therefore stays
 * {@code EventExecutor}. Nothing reachable through it is unordered - every child of the pool is the
 * same kind of single-threaded serial executor - so the ordering guarantee this class makes is not
 * weakened by what is reachable; a caller that calls {@code shutdownNow()} on it is misusing what it
 * was handed, the same way a caller can misuse any object it is given a reference to, and that is
 * not a hole this type can close without also closing the use it exists for.
 *
 * <h2>What it costs</h2>
 *
 * <p>A handover is not free and this is where the decision to declare a phase offloaded is paid for.
 * {@code OffloadCostDriver} in {@code aether-connex-benchmarks} measures it and is the only place the
 * actual figures live, because a number copied into a second file is a number nobody re-runs. What
 * holds regardless of the machine it is run on: there are two regimes, orders of magnitude apart. A
 * connection whose thread goes idle between packets pays a handover measured in microseconds, because
 * an idle thread has parked and an operating system decides when it wakes. A connection whose backlog
 * is growing faster than one thread can drain it - not a busy connection that is merely keeping up,
 * which still parks between packets and pays the first regime - pays a per-task cost two orders of
 * magnitude smaller, and the driver's own {@code submitOnlyNanosPerTask} figure shows that cost is
 * dominated by the submitting thread's own {@code execute()} against a queue that is never empty,
 * not by anything the offload thread does. Re-run the driver for the current numbers rather than
 * reading them here.
 *
 * <p>The handover's own maximum is worth reading as an observed outlier from one run rather than as a
 * rate: a parked thread is woken by the operating system's scheduler, nothing here has a claim on
 * when that happens, and one run's maximum is not "one handover in N" without a great many more runs
 * to back that ratio.
 *
 * <h2>What bounds a backlog, and what it costs when it is reached</h2>
 *
 * <p>One connection may have {@link #MAX_PENDING_PACKETS_PER_CONNECTION} packets handed over and not
 * yet handled, counted by a {@link Backlog} of its own that {@code PacketDispatcher} holds for the
 * connection's life. The count is raised before the handover and lowered when the listener returns,
 * so what it bounds is that connection's arrears and nothing else. Past it the dispatcher refuses
 * the packet and ends that connection with a diagnostic of its own, before the executor is asked to
 * take anything.
 *
 * <p>The alternative was the queue Netty gives by default, which is bounded by nothing. A handler
 * slower than the packets arriving for it would then grow that queue by the difference, every entry
 * holding a decoded packet reachable, for as long as a peer cared to keep writing - a peer-driven
 * {@link OutOfMemoryError} with no limit, no diagnostic and no close. A bound that refuses is worse
 * for the connection that reaches it and better for the process, and the process is what this class
 * has to keep.
 *
 * <p>The bound is per connection rather than per thread, and that is the whole of why the thread's
 * own queue is left unbounded. A maximum on the queue is a maximum on a thread every pinned
 * connection shares, and {@code execute()} refuses whoever hands over next rather than whoever
 * filled it - so one connection that stops draining would end its co-tenants' connections instead of
 * its own, on their next packet, which is a denial of service a peer reaches over the network with a
 * few connections and a few kilobytes. Counting per connection puts the refusal on the connection
 * that earned it and leaves every other connection on that thread untouched.
 *
 * <p>Packets are not the only measure. A connection also counts the bytes of the frames it has
 * waiting, and a packet that would take them past the offload queue limit of its phase
 * ({@link de.splatgames.aether.connex.api.protocol.PhaseAttributes#offloadQueueLimit()}, one mebibyte
 * unless the phase names another) is refused with the same diagnostic. A packet that arrives while
 * nothing waits is always taken, so one connection holds at most that limit plus one frame, and the
 * pool holds that times the number of offloaded connections that have not ended. A connection that
 * has ended holds its waiting packets only in a phase that declared delivery after close, and
 * otherwise the one packet its listener is being called with. What a
 * decoded packet weighs on the heap is the application's own packets' business; the frame is what
 * can be counted before it is decoded.
 *
 * <h2>What happens to packets of a connection that has ended</h2>
 *
 * <p>A packet that still waits when its connection ends - closed by the application, refused by
 * Connex, or closed by the peer or the network - is skipped when its turn comes: the listener is not
 * called, and its place and bytes are given back. That is what keeps a connection that has gone from
 * occupying the thread it shares with others, one listener call per packet it left behind. A phase
 * that needs every packet once read declares
 * {@link de.splatgames.aether.connex.api.protocol.PhaseAttributes#withDeliveryAfterClose(boolean)},
 * and its packets are delivered as before.
 *
 * <p>The packet itself is let go of the moment the connection ends and not when its turn comes. The
 * task in the thread's queue is a {@link Backlog.Waiting place} the connection's {@link Backlog} can
 * also reach, and {@link Backlog#end()} empties every place whose phase did not declare delivery
 * after close. What stays in the thread's queue until its turn is the empty task - the same size
 * whatever the packet was - which costs a check and no listener call. Without that, a thread inside
 * a long listener call would keep the packets of every connection that came and went meanwhile, one
 * queue limit for each, with nothing bounding the sum.
 *
 * <p>What the bound is not is backpressure. Nothing here turns a connection's reads off, because
 * backpressure is a property of the connection - what stops it is auto-read - and it belongs where
 * reads are rather than on a thread pool that cannot see them.
 *
 * <h2>Thread safety</h2>
 *
 * <p>Safe to share: one instance serves every connection, and both methods may be called from any
 * thread. The threads it creates are not daemon threads, on purpose - work handed to a connection is
 * real work, and a JVM that has stopped everything else still owes it - so a dispatcher whose threads
 * have started keeps the JVM alive until {@link #shutdownGracefully()} completes. Those threads start
 * lazily, on the first task actually handed to that thread, the same as any {@code SingleThreadEventExecutor}:
 * constructing this class and calling {@link #forConnection(Channel)} without ever submitting work
 * starts no thread and holds the JVM open for nothing, so {@link #shutdownGracefully()} only matters
 * once work has actually been handed over.
 *
 * <p>{@link #shutdownGracefully()} does not reject work handed to it afterward. A task submitted
 * during the quiet period is accepted, run, and restarts that period, the same as any Netty executor
 * mid-shutdown - so a caller that keeps handing work to a connection's executor after asking the pool
 * to stop gets silent acceptance rather than a rejection, and an indefinitely extended teardown rather
 * than a bounded one. Stop handing work to a connection before shutting the pool down if a bounded
 * teardown matters.
 *
 * <h2>Asking for a thread while the pool is being stopped</h2>
 *
 * <p>What it hands out and what stops it are one decision rather than two, because a pool that has
 * never been asked for a thread answers {@link #shutdownGracefully()} without touching its group at
 * all. Two calls settling that separately can both be right and still leave a thread nothing stops:
 * the shutdown sees a pool nobody has used and answers already-done, and the asker one instruction
 * behind is handed a thread of a group that call decided never to touch. The JVM then does not exit,
 * because these threads are not daemon threads. So both calls turn on one atomic state, and what that
 * state buys is the pair rather than a winner: a shutdown answered without touching the group is one
 * no thread of that group has been handed out for or ever will be, and a thread handed out at that
 * same instant is one whose pool that same shutdown puts through a real, waiting teardown.
 *
 * <p>{@link #forConnection()} and {@link #forConnection(Channel)} therefore answer {@code null} once
 * a shutdown of this pool has taken effect. That is not an error and is not reported as one: a caller
 * that asked at that moment is a connection arriving while the application is shutting down, and what
 * it does about it is the caller's own decision -
 * {@link de.splatgames.aether.connex.ConnexChannel#install} handles such a connection's offloaded
 * phases on its event loop instead, which its own documentation says. What "taken effect" leaves
 * open, and what this class does not close: a caller asking at the instant a pool that was already
 * serving is asked to stop may still be handed a thread, and {@link #shutdownGracefully()} does put
 * that thread's pool through a real, waiting teardown rather than abandoning it - but "waiting"
 * there means waiting for the pool's own {@link EventExecutorGroup#shutdownGracefully()} to consider
 * every child stopped, and a child that was handed out and never started, because nothing had yet
 * submitted it a task, is one such a teardown can terminate without ever starting - the same
 * optimization {@link #shutdownGracefully()}'s own fast path above relies on for a whole pool nobody
 * has used, applied by Netty per child rather than per pool. A caller that remembers a thread handed
 * out this way and hands it real work only later - {@link de.splatgames.aether.connex.ConnexChannel}
 * is such a caller, holding the choice on the channel for a connection's whole life rather than using
 * it the instant it is chosen - can therefore still see a
 * {@link java.util.concurrent.RejectedExecutionException} out of that later submission, even though
 * this pool never leaked a thread and even though {@link #shutdownGracefully()}'s own future waited
 * for and saw that exact child terminate. Closing this fully would mean either starting every child
 * the instant it is chosen, which spends the cost the lazy-start paragraph above says this class
 * exists to avoid for a connection that never sends a packet of its offloaded phase, or blocking
 * {@link #shutdownGracefully()} until every thread ever handed out has actually run something, which
 * this class has no way to learn on its own. Neither is done here. A channel this pool already chose
 * a thread for before being asked to stop is answered with that same thread on every later call
 * regardless, for the reason given above: that choice was made while the pool was serving, so if a
 * task ever did reach it in time to start it, the same shutdown this races is one that waits for it,
 * and if none did, answering the memo instead of {@code null} costs nothing a caller that never uses
 * it will ever observe.
 *
 * <p>Nothing reachable from what {@link #forConnection()} returns is a
 * {@code ChannelHandlerContext} or leads to one. An executor is a place to run work and knows nothing
 * about a pipeline.
 *
 * {@snippet lang=java :
 * // One pool for the engine, sized once.
 * OrderedOffloadDispatcher offload = new OrderedOffloadDispatcher(4);
 *
 * // One thread per connection, chosen once when the connection appears and remembered by the
 * // caller for as long as it lives. Handing it to the dispatcher rather than to the pipeline is
 * // what keeps the handler itself on the connection's event loop. Null once this pool has been
 * // asked to stop, and the dispatcher takes that as "handle every phase inline".
 * EventExecutor forThisConnection = offload.forConnection();
 * PacketDispatcher dispatcher = new PacketDispatcher(
 *         table, protocol, PacketDirection.TO_ACCEPTOR, listeners, protocol.initialPhase(),
 *         forThisConnection);
 * channel.pipeline().addLast(PipelineSlots.PACKET_DISPATCHER, dispatcher);
 *
 * // Every piece of that connection's work goes to the same executor, so it runs in the order it
 * // was handed over - including work handed over after the connection re-enters a later offloaded
 * // phase, because the caller keeps the same executor rather than asking for a second one.
 *
 * // When the engine stops.
 * offload.shutdownGracefully();
 * }
 *
 * @author Erik Pförtner
 * @see PacketDispatcher
 * @since 0.1.0
 */
public final class OrderedOffloadDispatcher {

    /**
     * How many packets one connection may have handed over and not yet handled: eight thousand one
     * hundred and ninety-two.
     *
     * <p>A count beside a size: the bytes waiting are bounded separately, by the offload queue limit
     * the phase declares ({@link de.splatgames.aether.connex.api.protocol.PhaseAttributes#offloadQueueLimit()}),
     * counted by {@link Backlog#reserveBytes(int, int)}. The count bounds what many small packets
     * cost in objects and in calls of the listener, which a byte limit alone would let grow to one
     * packet per few bytes.
     *
     * <p>A connection this many packets behind is not going to catch up. A phase declares offloading
     * because its listener waits for something, and something worth waiting for takes long enough
     * that eight thousand of them is arrears measured in seconds rather than a burst - so this is
     * far above what a connection that is keeping up ever holds. A connection past it is ended
     * rather than allowed to queue more, and no other connection is affected by its arrears.
     */
    static final int MAX_PENDING_PACKETS_PER_CONNECTION = 8192;

    /**
     * Keys the chain of {@link PinnedThread} records {@link #forConnection(Channel)} builds for a
     * channel: one node per pool that has ever asked, each holding that pool's own thread and a link
     * to the node recorded before it, so every pool that has asked keeps its own pinning rather than
     * the last asker displacing an earlier one.
     *
     * <p>One key for the whole class, with the pool that chose each node carried in the node itself
     * rather than in the key's name. A key made per instance would name the pool exactly, and it
     * would also outlive it: Netty's constant pool holds every name it is asked for in a map with no
     * removal path, so a key per dispatcher costs one entry of that map for the life of the JVM per
     * dispatcher ever constructed, while a chain on a channel is collected with the channel that
     * carries it.
     */
    private static final AttributeKey<PinnedThread> CONNECTION_EXECUTOR =
            AttributeKey.valueOf(OrderedOffloadDispatcher.class, "connection-executor");

    /**
     * The pool every connection's thread is taken out of.
     *
     * <p>A {@link DefaultEventExecutorGroup} by construction rather than by parameter: its children
     * are single-threaded serial executors, which is the whole ordering guarantee, and a group
     * arriving from outside could be an unordered one.
     */
    private final EventExecutorGroup group;

    /**
     * Whether this pool has handed an executor out of {@link #group} and whether it has been asked
     * to stop, held as one value because the two questions have one answer.
     *
     * <p>Every transition is a compare-and-exchange on this one reference, so the order the two
     * questions are answered in is the order the JVM gives accesses to this field and not a
     * coincidence of which thread was scheduled. Handing out and stopping each read what the other
     * wrote or lose to it outright: there is no interleaving in which a shutdown answers
     * already-done and an executor of this group is handed out anyway.
     */
    private final AtomicReference<PoolState> state = new AtomicReference<>(PoolState.UNUSED);

    /**
     * Creates a pool of the given size.
     *
     * <p>The size is how many connections can be handled at the same time, not how many connections
     * there may be: connections share threads, and one thread serves as many of them as are pinned
     * to it. A handler that blocks therefore blocks every other connection sharing its thread, which
     * is the same rule the event loop has, with a smaller blast radius.
     *
     * <p>The threads are named {@code connex-offload-<pool>-<n>} so that a stack dump says which
     * connections a wedged handler is holding up.
     *
     * <p>The queue in front of each thread is Netty's default and is bounded by nothing, which is
     * deliberate and is not the absence of a limit: what a connection may pile up is bounded by
     * {@link #MAX_PENDING_PACKETS_PER_CONNECTION}, counted per connection by the {@link Backlog} its
     * dispatcher holds. A maximum on the thread's own queue would be a maximum on something every
     * connection pinned to that thread shares, and it would refuse whoever handed over next rather
     * than whoever filled it - see this class's own documentation, under "What bounds a backlog, and
     * what it costs when it is reached".
     *
     * @param threads how many threads the pool runs, at least one
     * @throws IllegalArgumentException if the thread count is below one
     */
    public OrderedOffloadDispatcher(final int threads) {
        if (threads < 1) {
            throw new IllegalArgumentException("An offload pool runs at least one thread, but "
                    + threads + " were asked for.");
        }
        this.group = new DefaultEventExecutorGroup(threads, new DefaultThreadFactory("connex-offload"));
    }

    /**
     * Returns the one thread of the pool a connection is to use for its whole life, choosing it the
     * first time this channel asks and returning the same one on every later call for the same
     * channel.
     *
     * <p>The channel is where the choice is remembered: the first call this pool makes for a given
     * {@code channel} hands out the next thread of the pool and records it against that channel, and
     * every later call this pool makes for the same channel - whether from a first offloaded phase, a
     * return to one after leaving it, or a second offloaded phase entered later in the connection's
     * life - reads that same recorded executor back rather than choosing again. That is what keeps one
     * connection on one thread for its whole life even though phases, not connections, are what
     * declare offloading.
     *
     * <p>What is recorded against the channel is a chain of records, one per pool that has ever asked
     * for that channel: each node holds the thread that pool chose, together with a link to the node
     * recorded before it, and a pool reads back only the node whose owner is itself. A channel that
     * already carries another pool's record is therefore answered with a thread of this pool's own as
     * well, appended ahead of what was already there rather than displacing it - so a channel handed
     * to two pools keeps one pinning for each, and neither pool ever has to choose again for a channel
     * it has already been given a thread for.
     *
     * <p>A call answered from the channel's own record takes nothing out of the pool's rotation, so
     * repeat calls for one connection do not decide which thread the next connection is given. Two
     * threads asking this pool for one channel at the same time still get one thread between them:
     * the choice that did not reach the channel is discarded, and the connection keeps whichever one
     * did.
     *
     * <p>A pool whose shutdown has taken effect answers {@code null} instead of choosing a thread for
     * a channel it has never chosen one for, and records nothing against that channel. A channel it
     * had already chosen for is still answered with that same thread: the choice was made while this
     * pool was serving, so the shutdown now under way is one that waits for it. See this class's own
     * documentation, under "Asking for a thread while the pool is being stopped", for what that
     * leaves out and why it is safe.
     *
     * @param channel the connection this executor is for, never {@code null}
     * @return the executor this connection's offloaded work is to be handed to, or {@code null} if
     *         this pool has stopped choosing threads and never chose one for this channel
     */
    public @Nullable EventExecutor forConnection(final @NotNull Channel channel) {
        final Attribute<PinnedThread> attribute = channel.attr(CONNECTION_EXECUTOR);
        while (true) {
            final PinnedThread current = attribute.get();
            final PinnedThread mine = findOwn(current);
            if (mine != null) {
                return mine.executor();
            }
            if (!mayStillHandOneOut()) {
                return null;
            }
            final EventExecutor candidate = this.group.next();
            final PinnedThread appended = new PinnedThread(this, candidate, current);
            if (attribute.compareAndSet(current, appended)) {
                return candidate;
            }
            // Another thread of this same pool published its own node for this channel between the
            // read above and this compare-and-set; the candidate just chosen is discarded and the
            // loop reads the chain again, where that other thread's node is now found by this pool's
            // own owner check.
        }
    }

    /**
     * Walks a chain of {@link PinnedThread} records looking for the one this instance owns.
     *
     * @param head the most recently recorded node, or {@code null} if the channel carries none yet
     * @return this instance's own node in the chain, or {@code null} if no pool has ever recorded one
     *         for it on this channel
     */
    private @Nullable PinnedThread findOwn(final @Nullable PinnedThread head) {
        for (PinnedThread node = head; node != null; node = node.next()) {
            if (node.owner() == this) {
                return node;
            }
        }
        return null;
    }

    /**
     * Returns the one thread of the pool a connection is to use for its whole life, for a caller with
     * no {@code Channel} to key that choice on.
     *
     * <p>Called once per connection, when it appears. What comes back is a single-threaded executor,
     * so work handed to it runs in the order it was handed over, and holding it for the connection's
     * life is what makes that ordering the connection's rather than a coincidence. Threads are
     * handed out in turn, so connections spread across the pool.
     *
     * <p>Calling this a second time for the same connection is the one way to break what this class
     * exists for: the connection would then have two threads, its work would be split between them,
     * and two packets that arrived in order could be handled in either. Nothing here can detect
     * that - this overload has no identity to key a memoised choice on - so it is a contract with
     * the caller rather than a check, and the caller keeps its end of it by remembering what it was
     * handed. {@link de.splatgames.aether.connex.ConnexChannel} is that caller in this framework: it
     * records the executor on the channel beside the instance whose pool it came from, and reads it
     * back on every later install into the same channel.
     *
     * <p>A pool whose shutdown has taken effect answers {@code null} rather than a thread of a group
     * it is giving up. See this class's own documentation, under "Asking for a thread while the pool
     * is being stopped", for why that answer and the shutdown's own cannot disagree.
     *
     * @return the executor this connection's offloaded work is to be handed to, or {@code null} if
     *         this pool has stopped choosing threads
     */
    public @Nullable EventExecutor forConnection() {
        if (!mayStillHandOneOut()) {
            return null;
        }
        return this.group.next();
    }

    /**
     * Moves this pool into the state in which it serves connections, unless it has already been
     * asked to stop.
     *
     * <p>The one write that makes a pool's shutdown a real one. It is a compare-and-exchange rather
     * than a read followed by a write, because a read that finds this pool unused and a write that
     * marks it serving are, between them, the window in which
     * {@link #shutdownGracefully()} can answer already-done for a pool that is being handed a thread.
     *
     * @return {@code true} if the caller may be handed a thread of {@link #group}, and {@code false}
     *         if a shutdown of this pool has taken effect and it hands nothing more out
     */
    private boolean mayStillHandOneOut() {
        final PoolState witness = this.state.compareAndExchange(PoolState.UNUSED, PoolState.SERVING);
        return witness == PoolState.UNUSED || witness == PoolState.SERVING;
    }

    /**
     * Stops the pool once the work already handed to it has run, and returns the future that
     * completes when its last thread has ended.
     *
     * <p>Graceful rather than immediate: a connection's packets that have been handed over and not
     * yet handled are handled, rather than dropped part-way through a conversation. Work handed over
     * after this call is accepted rather than rejected, and each such task restarts the quiet period -
     * see the class-level thread-safety note for what that means for a bounded teardown.
     *
     * <p>Not optional, once {@link #forConnection()} or {@link #forConnection(Channel)} has handed an
     * executor of this pool out at least once: its threads are not daemon threads, so a JVM whose
     * application has finished does not exit until this has been called and completed. A pool that
     * has never handed an executor out is answered here with an already-succeeded future and this
     * pool's group is never touched - {@link EventExecutorGroup#shutdownGracefully()} starts every
     * one of its children just to run their termination loop, even one that never ran a task, so
     * calling it on a pool nobody ever asked for an executor would start every thread it was sized
     * for only to stop them again, which is worse than doing nothing.
     *
     * <p>That answer cannot be overtaken by a caller asking for a thread at the same moment: the
     * pool it was given for is one this call has already closed to further askers, and both hands
     * out and stops through one atomic state. A pool answered already-done here has handed nothing
     * out, will hand nothing out, and can start no thread; a pool that hands a thread out at that
     * instant is answered here with a shutdown that waits for it. See this class's own
     * documentation, under "Asking for a thread while the pool is being stopped".
     *
     * @return the future that completes when every thread of the pool has ended, or an
     *         already-succeeded one if this pool never handed an executor out
     */
    public @NotNull Future<?> shutdownGracefully() {
        if (!closeToLaterAskers()) {
            return ImmediateEventExecutor.INSTANCE.newSucceededFuture(null);
        }
        return this.group.shutdownGracefully();
    }

    /**
     * Stops the pool as {@link #shutdownGracefully()} does, with a quiet period and a timeout of the
     * caller's choosing instead of Netty's defaults.
     *
     * <p>For an owner that knows nothing will hand this pool work any more, because every connection
     * it served has already ended: {@link de.splatgames.aether.connex.Connex} is that owner, and it
     * passes no quiet period at all. Work already handed over still runs before a thread ends. Work
     * handed over after the pool has ended is refused with a
     * {@link java.util.concurrent.RejectedExecutionException} rather than accepted, which the
     * connection that handed it over answers by ending, so a shorter quiet period is only right where
     * no connection is left to hand anything over.
     *
     * @param quietPeriod how long a thread waits for no more work to arrive before it ends, from
     *                    {@code 0}
     * @param timeout     the longest a thread waits in total before it ends regardless, at least
     *                    {@code quietPeriod}
     * @param unit        the unit of both durations
     * @return the future that completes when every thread of the pool has ended, or an
     *         already-succeeded one if this pool never handed an executor out
     * @throws NullPointerException     if the unit is {@code null}
     * @throws IllegalArgumentException if the quiet period is negative or the timeout is shorter
     *                                  than it
     */
    public @NotNull Future<?> shutdownGracefully(final long quietPeriod, final long timeout,
                                                 final @NotNull TimeUnit unit) {
        Objects.requireNonNull(unit, "unit");
        if (quietPeriod < 0 || timeout < quietPeriod) {
            throw new IllegalArgumentException("A shutdown waits a quiet period of zero or more and a "
                    + "timeout of at least that long, but was asked for " + quietPeriod + " and "
                    + timeout + " " + unit + ".");
        }
        if (!closeToLaterAskers()) {
            return ImmediateEventExecutor.INSTANCE.newSucceededFuture(null);
        }
        return this.group.shutdownGracefully(quietPeriod, timeout, unit);
    }

    /**
     * Closes the pool to later askers, and says whether its group has to be stopped at all.
     *
     * @return {@code false} if this pool never handed an executor out, so that its group must not be
     *         touched, and {@code true} if a thread may have been handed out and the group is to be
     *         stopped
     */
    private boolean closeToLaterAskers() {
        final PoolState witness = this.state.compareAndExchange(PoolState.UNUSED, PoolState.STOPPED_UNUSED);
        if (witness == PoolState.UNUSED || witness == PoolState.STOPPED_UNUSED) {
            return false;
        }
        // Reached only from SERVING or STOPPING, and nothing ever writes SERVING again once this
        // read has seen something else, so a plain write is enough to close the pool to later
        // askers. A second call finds STOPPING and asks the group again, which is what makes this
        // idempotent for a pool that did hand a thread out.
        this.state.set(PoolState.STOPPING);
        return true;
    }

    /**
     * Whether {@link #shutdownGracefully()} has been called at least once, for a caller deciding
     * whether a thread it remembers from an earlier call to {@link #forConnection()} or
     * {@link #forConnection(Channel)} is still one this pool would hand out today.
     *
     * <p>{@link de.splatgames.aether.connex.ConnexChannel} is that caller: it remembers the executor
     * an install chose on the channel that install was for, beside the instance whose pool it came
     * from, and reads that memo back on a later install into the same channel rather than asking this
     * pool again. A memo written while this pool was serving is safe to keep reading back for as long
     * as this pool keeps serving, but a memo read back once this pool has since been asked to stop -
     * whether that shutdown has completed or is only under way - is a reference into a pool whose
     * threads {@link #shutdownGracefully()} is stopping or has already stopped, and handing it out
     * again risks a {@link java.util.concurrent.RejectedExecutionException} on the first task given
     * to it rather than the documented "handled inline" fallback such a caller means to fall back to.
     * This exists so that caller can tell the two cases apart before trusting its own memo, rather
     * than finding out from the exception.
     *
     * <p>A single volatile read of the same state {@link #forConnection()},
     * {@link #forConnection(Channel)} and {@link #shutdownGracefully()} all coordinate through, and
     * once it answers {@code true} it never answers {@code false} again for the life of this pool -
     * the state this reads only ever moves toward a stopped state, never away from one. It is a
     * snapshot rather than a coordinated decision: nothing here is compared-and-exchanged against a
     * concurrent {@link #shutdownGracefully()}, so a caller racing this against that call may read
     * {@code false} for an instant in which a shutdown has already been asked for and not yet
     * published. That is not a hole in what this method is for: the one decision it feeds is whether
     * to keep trusting an old memo rather than whether a fresh thread may be taken, and
     * {@link #forConnection()}/{@link #forConnection(Channel)} are what decide that, safely, on
     * every call regardless of what this answered a moment earlier.
     *
     * @return {@code true} if {@link #shutdownGracefully()} has been called at least once
     */
    public boolean hasBeenAskedToStop() {
        final PoolState current = this.state.get();
        return current == PoolState.STOPPED_UNUSED || current == PoolState.STOPPING;
    }

    /**
     * What a pool has done with its threads so far, which is the one thing handing a thread out and
     * stopping the pool both decide on.
     *
     * <p>A pool moves through this in one direction only, and never leaves the state it stops in.
     * The two stopped states are told apart because they answer a second
     * {@link #shutdownGracefully()} differently: one has a group that was never touched and must
     * stay untouched, and the other has a group already stopping that a repeat call may ask again.
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    private enum PoolState {

        /**
         * No thread has been handed out and no shutdown has been asked for, which is where every
         * pool starts.
         */
        UNUSED,

        /**
         * A thread has been handed out, so this pool's group has to go through a real shutdown.
         */
        SERVING,

        /**
         * A shutdown was asked for before any thread was handed out: the group was never touched,
         * no thread of it can ever start, and this pool hands nothing out any more.
         */
        STOPPED_UNUSED,

        /**
         * A shutdown was asked for after a thread had been handed out, so the group's own shutdown
         * is under way and is what the threads already handed out are stopped by.
         */
        STOPPING
    }

    /**
     * One pool's own thread for a channel, linked to the record of whichever pool asked before it.
     *
     * <p>The attribute the chain is stored under is static, so every pool reads the same slot, and
     * the owner is what a pool checks, node by node, before treating one as its own choice - a
     * channel handed to more than one pool grows one node per pool that has asked rather than
     * replacing what is already there, so each pool keeps its own pinning for the channel's whole
     * life.
     *
     * @param owner    the pool that chose the thread, compared by identity and never called
     * @param executor the thread that pool chose for this channel
     * @param next     the record for whichever pool asked before this one, or {@code null} if none had
     * @author Erik Pförtner
     * @since 0.1.0
     */
    private record PinnedThread(@NotNull OrderedOffloadDispatcher owner, @NotNull EventExecutor executor,
                                 @Nullable PinnedThread next) {
    }

    /**
     * How many packets one connection has handed to its offload thread and not yet had handled.
     *
     * <p>One of these belongs to one connection, for that connection's whole life, and it is the
     * whole of what bounds a connection's arrears: {@link PacketDispatcher} reserves a place before
     * it hands a packet over and gives it back once the listener has returned, and a connection that
     * cannot reserve one is ended rather than allowed to queue another packet. Because the count is
     * the connection's own, a connection that has stopped draining costs itself and no other
     * connection sharing its thread.
     *
     * <p>The bytes of the frames that wait are counted beside the packets, and bounded by the limit
     * the phase of each packet declares; see {@link #reserveBytes(int, int)}. And a backlog knows
     * whether its connection has {@linkplain #end() ended}, which is what lets the offload thread skip
     * a packet that waited for a connection nobody can answer any more.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Safe to use from the two threads one connection has, and from any other thread for
     * {@link #end()}, which is the only reason this is a type rather than a field:
     * {@link #reserve()} is called on the connection's event loop and {@link #release()} on its
     * offload thread, so the count is written from both and neither may read a stale one. Exactly
     * one thread ever reserves, which is what makes an increment that overshoots and is taken back
     * again safe - no second reserver can see the overshoot and refuse on it.
     *
     * {@snippet lang=java :
     * Backlog backlog = new Backlog();
     *
     * // On the connection's event loop, before the handover.
     * if (!backlog.reserve()) {
     *     // This connection is too far behind; end it rather than queueing another packet.
     *     return;
     * }
     * executor.execute(() -> {
     *     try {
     *         packet.handle(listener);
     *     } finally {
     *         backlog.release();   // on the offload thread, once the listener has returned
     *     }
     * });
     * }
     *
     * @author Erik Pförtner
     * @see PacketDispatcher
     * @since 0.1.0
     */
    public static final class Backlog {

        /**
         * Ends a suspension only if it is still the one a reclaim started under, in one step.
         */
        private static final AtomicIntegerFieldUpdater<Backlog> SUSPENDED_BY =
                AtomicIntegerFieldUpdater.newUpdater(Backlog.class, "suspendedBy");

        /**
         * How many packets this connection has handed over and not yet had handled.
         *
         * <p>An atomic rather than a plain field because the two threads one connection has both
         * write it. It holds no state anything looks up - the frozen table, the phase and the
         * listener are all read without coordination, on the event loop, and none of them is here -
         * so what this coordinates is the delivery of a packet that has already been looked up and
         * decoded, on a path that crosses a thread boundary by construction.
         */
        private final AtomicInteger pending = new AtomicInteger();

        /**
         * How many bytes of frames this connection has handed over and not yet had handled, counted
         * beside {@link #pending} for the same reason and on the same two threads.
         */
        private final AtomicLong pendingBytes = new AtomicLong();

        /**
         * Whether this connection has ended: closed by the application, refused by Connex, or closed
         * underneath. Written once, from whichever thread learns it first, and read by the offload
         * thread before every delivery, so it is volatile.
         */
        private volatile boolean ended;

        /**
         * The place parked last, which the next one is linked behind. Read and written by the
         * connection's event loop alone.
         */
        private @Nullable Waiting<?> newest;

        /**
         * Where {@link #end()} starts to walk: the place taken last, or the first one parked while
         * none has been taken. Every place still waiting is linked behind it, and none before it is
         * reachable from here, so a place that was taken is not kept by this backlog once a later
         * one has been.
         *
         * <p>Written by the event loop for the first place only, before the task for it is queued,
         * and by the offload thread from then on; read by whichever thread ends the connection.
         */
        private volatile @Nullable Waiting<?> oldest;

        /**
         * Whether the tasks of this connection leave their packets in place, see {@link #suspend()}:
         * zero while they do not, and otherwise the number of the request that asked for it, so that a
         * {@link #reclaim(Reclaimer)} ends only the request it started under and not one that arrived
         * while it walked. Written by the offload thread and by the event loop, read by both.
         */
        private volatile int suspendedBy;

        /**
         * The steps of this connection that wait for its offload thread, oldest first. Added to by
         * whoever hands a step over, taken from by the connection's turn on the offload thread, and
         * emptied of the packets that are not kept by {@link #end()}.
         */
        private final Queue<Runnable> steps = new ConcurrentLinkedQueue<>();

        /**
         * The entry this connection has, or would next get, in the queue of its offload thread.
         * Replaced by {@link #end()}.
         */
        private volatile Turn turn = new Turn(this);

        /**
         * The place of the packet this connection paused for when it handed the packet over, until
         * the event loop has run the task the offload thread queues when it takes the packet to call
         * its listener. Written and read by the event loop; cleared by whichever thread ends the
         * connection.
         */
        private volatile @Nullable Waiting<?> awaited;

        /**
         * The offload thread of this connection, known from the first step handed over.
         */
        private volatile @Nullable EventExecutor thread;

        /**
         * How many times {@link #suspend()} was called. Any thread may call it, so the count is atomic.
         */
        private final AtomicInteger suspensions = new AtomicInteger();

        /**
         * Creates an empty backlog for one connection.
         */
        public Backlog() {
        }

        /**
         * Links the place of a packet that is about to be handed over, so that {@link #end()} can
         * empty it.
         *
         * <p>Called on the connection's event loop, once per packet and before the place is handed
         * to the offload thread as its task. The places form a chain in the order they were parked,
         * which is the order the thread runs them in. It orders nothing itself - the thread's queue
         * does that - and exists so that the end of the connection can reach the packets the tasks
         * in that queue hold. If the connection has already ended, the place of a packet that is not
         * kept after the end is emptied here.
         *
         * @param place the place, which has not been parked before
         * @since 0.1.3
         */
        public void park(final @NotNull Waiting<?> place) {
            final Waiting<?> before = this.newest;
            this.newest = place;
            if (before == null) {
                this.oldest = place;
            } else {
                before.next = place;
            }
            // Read after the place was linked: an end that ran before the link is seen here, and
            // one that runs after it finds the place in the chain.
            if (this.ended && !place.keptAfterTheEnd) {
                place.claim();
            }
        }

        /**
         * Takes the packet out of a place whose turn has come.
         *
         * <p>Called by the place's own task when it starts, on the offload thread. The thread runs
         * the tasks of one connection in the order they were parked, so every place parked before
         * this one has been taken, and {@link #end()} need not look at them again.
         *
         * @param place the place whose task is starting
         * @param <T>   the type of what waited
         * @return the packet, or {@code null} if the connection ended while it waited and its phase
         *         did not declare delivery after close
         * @since 0.1.3
         */
        public <T> @Nullable T take(final @NotNull Waiting<T> place) {
            if (this.suspendedBy != 0) {
                // Left where it is, and oldest with it, so that the event loop finds it: see suspend().
                return null;
            }
            this.oldest = place;
            return place.claim();
        }

        /**
         * Records, on the event loop and before the place is handed to the offload thread, that the
         * connection pauses behind the packet in this place. Until
         * {@link #theListenerWasEntered(Waiting)} is called for it, {@link #awaitsTheListener()}
         * answers {@code true}.
         *
         * @param place the place of the packet the connection pauses behind
         * @since 0.1.3
         */
        public void awaitTheListenerOf(final @NotNull Waiting<?> place) {
            this.awaited = place;
        }

        /**
         * Records that the listener of the packet in this place has been entered. Called on the
         * event loop, by a task the offload thread queued there when it took the packet: what the
         * event loop ran before that task was queued before the listener was entered.
         *
         * @param place the place whose packet was taken
         * @since 0.1.3
         */
        public void theListenerWasEntered(final @NotNull Waiting<?> place) {
            if (this.awaited == place) {
                this.awaited = null;
            }
        }

        /**
         * Answers whether the connection paused behind a packet whose listener has not been entered
         * yet: the packet still waits for the offload thread. A task the event loop runs meanwhile
         * was not queued by that listener.
         *
         * @return {@code true} between the hand-over of such a packet and the task queued at its take
         * @since 0.1.3
         */
        public boolean awaitsTheListener() {
            return this.awaited != null;
        }

        /**
         * Takes a place and the bytes for a packet that was {@linkplain #reclaim(Reclaimer)
         * reclaimed} and goes back to the offload thread, without a limit: the packet was inside
         * both limits when it was first handed over, and refusing it now would lose a packet the
         * connection had already accepted.
         *
         * @param bytes the length of the frame the packet was decoded from
         * @since 0.1.3
         */
        public void reserveAgain(final int bytes) {
            this.pending.incrementAndGet();
            this.pendingBytes.addAndGet(bytes);
        }

        /**
         * Stops this connection's waiting packets from being handed to their listener until the
         * event loop has {@linkplain #reclaim(Reclaimer) reclaimed} them.
         *
         * <p>Called by the thread that asks for a move into a phase that holds frames back, before
         * its call returns: the listener of a packet on the connection's offload thread, or any
         * other thread, also one such a listener waits for. Everything the peer sent behind that
         * moment and the event loop has already handed over waits for the offload thread. Their
         * tasks can start before the event loop has made the move; with this set they take nothing,
         * and the packets stay in their places for the event loop to judge. When the offload thread
         * itself calls, or a listener on it waits for the call, none of those tasks can be in
         * between. A packet a task took before another thread's call was handled before the move
         * was asked for.
         *
         * @since 0.1.3
         */
        public void suspend() {
            int request = this.suspensions.incrementAndGet();
            if (request == 0) {
                request = this.suspensions.incrementAndGet();
            }
            this.suspendedBy = request;
        }

        /**
         * Takes a {@link #suspend()} back, on the offload thread that asked for it: the tasks of this
         * connection take their packets again.
         *
         * <p>For a listener call that finds, after it suspended, that the connection has closed
         * underneath. The event loop has then already been through the end of the connection, or is
         * about to see the suspension there; nothing will make the move the listener asked for, and
         * without this the packets a phase keeps for delivery after close would wait for a reclaim
         * that never comes.
         *
         * @since 0.1.3
         */
        public void resume() {
            this.suspendedBy = 0;
        }

        /**
         * Returns whether {@link #suspend()} was called and that request has neither been reclaimed
         * nor taken back since.
         *
         * @return {@code true} while waiting packets are left in their places
         * @since 0.1.3
         */
        public boolean isSuspended() {
            return this.suspendedBy != 0;
        }

        /**
         * Takes every packet that still waits out of its place and hands it to the caller, oldest
         * first, and lets later packets be taken by their tasks again, unless {@link #suspend()} was
         * called while this walked: that request stays, for the reclaim of the move it asked for.
         *
         * <p>Called on the connection's event loop, which is also the only thread that parks, so
         * nothing is added while this walks. The offload thread may take from a place at the same
         * moment; a packet goes to exactly one of the two, because both take it out with one atomic
         * exchange. The tasks of the places emptied here stay in the thread's queue, find nothing,
         * and give their count back, as after {@link #end()}.
         *
         * @param reclaimer told each place that still held its packet, and the packet
         * @since 0.1.3
         */
        public void reclaim(final @NotNull Reclaimer reclaimer) {
            final int request = this.suspendedBy;
            // Whatever was awaited is taken back with the rest or is with its listener already.
            this.awaited = null;
            for (Waiting<?> place = this.oldest; place != null; place = place.next) {
                final Object packet = place.claim();
                if (packet != null) {
                    reclaimer.reclaimed(place, packet);
                }
            }
            // Only the request this walk started under. A listener that suspended while it ran asked
            // for another move, and its packets stay in place for the reclaim of that move.
            if (request != 0) {
                SUSPENDED_BY.compareAndSet(this, request, 0);
            }
        }

        /**
         * What {@link #reclaim(Reclaimer)} hands the packets it took back to.
         *
         * @since 0.1.3
         */
        @FunctionalInterface
        public interface Reclaimer {

            /**
             * Receives one packet that waited and the place it waited in.
             *
             * @param place  the place, now empty
             * @param packet the packet that was in it
             */
            void reclaimed(@NotNull Waiting<?> place, @NotNull Object packet);
        }

        /**
         * Empties a place whose task the executor would not take, so that the packet is let go of
         * although no task will ever take it. The place stays in the chain, empty.
         *
         * @param place the place that was parked and then refused
         * @since 0.1.3
         */
        public void withdraw(final @NotNull Waiting<?> place) {
            place.claim();
        }

        /**
         * Takes a place for one packet about to be handed over, or refuses because this connection
         * already holds {@link #MAX_PENDING_PACKETS_PER_CONNECTION} of them.
         *
         * <p>Called on the connection's event loop and from nowhere else, which is what lets an
         * increment past the maximum be taken back again: no other thread reserves, so nothing can
         * observe the count while it is briefly one too high and refuse a packet on the strength of
         * it.
         *
         * @return {@code true} if the packet may be handed over, and {@code false} if this
         * connection is already at its maximum
         */
        public boolean reserve() {
            if (this.pending.incrementAndGet() > MAX_PENDING_PACKETS_PER_CONNECTION) {
                this.pending.decrementAndGet();
                return false;
            }
            return true;
        }

        /**
         * Gives back the place a packet took, once its listener has returned.
         *
         * <p>Called on the connection's offload thread, in a {@code finally}, so that a listener
         * that threw gives its place back exactly as one that returned normally does. A place never
         * given back would leave a connection permanently closer to its maximum for no reason a
         * reader of its traffic could see.
         */
        public void release() {
            this.pending.decrementAndGet();
        }

        /**
         * Takes room for the bytes of one frame about to be handed over, or refuses because they
         * would take this connection past the given limit.
         *
         * <p>A frame that arrives while nothing waits is always given room, whatever its size: the
         * framing layer has already bounded it, and refusing it would make a phase whose limit is
         * below its largest packet unusable rather than bounded. So what one connection holds is at
         * most the limit plus one frame.
         *
         * <p>Called on the connection's event loop and from nowhere else, after {@link #reserve()}
         * succeeded, which is what lets an addition past the limit be taken back again, the same way
         * {@link #reserve()} does: the other thread only ever lowers the count.
         *
         * @param bytes    the length of the frame the packet was decoded from, not negative
         * @param maxBytes how many bytes this connection may have waiting, as the phase of the packet
         *                 declares it, at least one
         * @return {@code true} if the packet may be handed over, and {@code false} if its bytes would
         * take this connection past the limit
         */
        public boolean reserveBytes(final int bytes, final int maxBytes) {
            final long after = this.pendingBytes.addAndGet(bytes);
            if (after - bytes > 0 && after > maxBytes) {
                this.pendingBytes.addAndGet(-bytes);
                return false;
            }
            return true;
        }

        /**
         * Gives back the room the bytes of one frame took, once its packet has been handled or
         * skipped.
         *
         * @param bytes the length the matching {@link #reserveBytes(int, int)} was given
         */
        public void releaseBytes(final int bytes) {
            this.pendingBytes.addAndGet(-bytes);
        }

        /**
         * Returns how many bytes of frames this connection has handed over and not yet had handled.
         *
         * <p>Exact on neither thread while the other is running, like {@link #pending()}, and there
         * for the same reason: so that a test can say what it observed.
         *
         * @return the bytes handed over and not yet handled
         */
        public long pendingBytes() {
            return this.pendingBytes.get();
        }

        /**
         * Records that this connection has ended, so that packets still waiting for it are skipped
         * unless their phase declared otherwise, and lets go of those packets at once.
         *
         * <p>Every {@linkplain #park place} whose packet is not kept after the end is emptied here,
         * and its task is taken out of this connection's line and told that it was
         * {@linkplain Waiting#skipped() skipped}, so that it gives back the count its packet took.
         * If no packet is kept, the steps that are no packet are dropped too, and the entry this
         * connection has in the queue of its offload thread is cut off from it: however long that
         * thread takes to get to the entry, it keeps nothing of the connection reachable. If a
         * packet is kept for after the end, the entry and the line stay until the thread has
         * handled it.
         *
         * <p>May be called from any thread and any number of times. A packet whose listener is
         * already running is not interrupted.
         */
        public void end() {
            this.ended = true;
            this.awaited = null;
            for (Waiting<?> place = this.oldest; place != null; place = place.next) {
                if (!place.keptAfterTheEnd) {
                    place.claim();
                }
            }
            // The steps of those packets leave this connection's line, so that nothing of an ended
            // connection waits behind whatever keeps the thread busy. A step is settled exactly
            // once: here, or by the turn that would have run it.
            boolean aPacketIsKept = false;
            for (final Iterator<Runnable> waiting = this.steps.iterator(); waiting.hasNext();) {
                if (!(waiting.next() instanceof final Waiting<?> place)) {
                    continue;
                }
                if (place.keptAfterTheEnd) {
                    aPacketIsKept = true;
                } else if (place.settle()) {
                    waiting.remove();
                    place.skipped();
                }
            }
            if (!aPacketIsKept) {
                // What is left is no packet: a step that lets the connection read again behind the
                // packets ahead of it. An ended connection reads nothing more, so the step is dropped
                // and not run. Where a packet is kept, it stays, in its place between the packets.
                this.steps.removeIf(step -> !(step instanceof Waiting<?>));
            }
            // With nothing left to run, the turn that may be waiting in the thread's queue is cut off
            // from this connection and stays there as an empty entry. With a packet kept for after
            // the end left, the turn keeps its place in the queue, so that what is delivered after
            // the end comes in the order it would have come.
            // One end at a time, so that no turn of an earlier end stays queued with the connection
            // still behind it. A step handed over while this runs is found by the second look, or
            // finds the new turn itself.
            synchronized (this.steps) {
                if (!this.steps.isEmpty()) {
                    return;
                }
                final Turn cutOff = this.turn;
                this.turn = new Turn(this);
                cutOff.backlog = null;
                final EventExecutor offloadThread = this.thread;
                if (offloadThread != null && !this.steps.isEmpty()) {
                    try {
                        schedule(offloadThread);
                    } catch (final RuntimeException thePoolHasStopped) {
                        // Nothing runs them any more; a stopped pool runs nothing for anyone.
                    }
                }
            }
        }

        /**
         * Hands a step of this connection to its offload thread: the task of a packet, or anything
         * else that has to run there in the connection's order.
         *
         * <p>The thread's own queue never holds more than one entry for this connection, its turn. A
         * turn runs the steps that wait in the line kept here, oldest first, until none is left or it
         * has run as many as one connection may have waiting at once; then it queues itself again
         * behind the other connections of the thread. So the steps of one connection run in the order
         * they were handed over, and what waits for the thread is kept with the connection, where its
         * end can take it away - see {@link #end()}.
         *
         * <p>A packet handed over after the end that is not kept for it is settled at once and never
         * waits. A step that is no packet is dropped without being run when the connection has ended
         * and none of its packets is kept for after the end: such a step exists to let the connection
         * read again behind the packets ahead of it, and an ended connection reads nothing more.
         *
         * @param thread the offload thread of this connection, the same on every call
         * @param step   what to run there
         * @throws RuntimeException what the thread throws if it takes no more tasks; the step is then
         *                          out of the line again
         * @since 0.1.3
         */
        public void execute(final @NotNull EventExecutor thread, final @NotNull Runnable step) {
            this.thread = thread;
            this.steps.add(step);
            if (this.ended && step instanceof final Waiting<?> place && !place.keptAfterTheEnd) {
                // The end may have looked through the line before this step was in it. It set the
                // mark first, so either it found the step or this finds the mark.
                if (place.settle()) {
                    this.steps.remove(step);
                    place.skipped();
                }
                return;
            }
            if (this.ended && !(step instanceof Waiting<?>)
                    && this.steps.stream().noneMatch(Waiting.class::isInstance)) {
                // As at the end: with no packet kept, a step that is no packet is not run any more.
                this.steps.remove(step);
                return;
            }
            try {
                schedule(thread);
            } catch (final RuntimeException thePoolHasStopped) {
                this.steps.remove(step);
                throw thePoolHasStopped;
            }
        }

        // Queues the turn of this connection unless it is queued already.
        private void schedule(final @NotNull EventExecutor thread) {
            final Turn mine = this.turn;
            if (mine.queued.compareAndSet(false, true)) {
                try {
                    thread.execute(mine);
                } catch (final RuntimeException thePoolHasStopped) {
                    mine.queued.set(false);
                    throw thePoolHasStopped;
                }
            }
        }

        /**
         * The one entry a connection has in the queue of its offload thread. It runs the steps of the
         * connection that wait, up to a limit, and queues the connection's turn again if more wait
         * afterwards. Cut off from its
         * connection by {@link #end()}, it is an empty entry that keeps nothing reachable.
         */
        private static final class Turn implements Runnable {

            private final AtomicBoolean queued = new AtomicBoolean();

            private volatile @Nullable Backlog backlog;

            private Turn(final @NotNull Backlog backlog) {
                this.backlog = backlog;
            }

            @Override
            public void run() {
                final Backlog connection = this.backlog;
                if (connection == null) {
                    return;
                }
                try {
                    // Until nothing waits, but no more steps than one connection may have waiting at
                    // once: a connection that is handed packets as fast as they are handled must
                    // not keep the thread from the other connections for good.
                    int left = MAX_PENDING_PACKETS_PER_CONNECTION;
                    Runnable step;
                    while (left > 0 && (step = connection.steps.poll()) != null) {
                        left--;
                        if (!(step instanceof final Waiting<?> place) || place.settle()) {
                            step.run();
                        }
                    }
                } finally {
                    this.queued.set(false);
                    final EventExecutor offloadThread = connection.thread;
                    if (offloadThread != null && !connection.steps.isEmpty()) {
                        try {
                            connection.schedule(offloadThread);
                        } catch (final RuntimeException thePoolHasStopped) {
                            // As for a task the pool refuses: what still waits is not run.
                        }
                    }
                }
            }
        }

        /**
         * Returns whether {@link #end()} has been called.
         *
         * @return {@code true} once this connection has ended
         */
        public boolean hasEnded() {
            return this.ended;
        }

        /**
         * Returns how many packets this connection has handed over and not yet had handled.
         *
         * <p>Exact on neither thread while the other is running, and it is not asked for a decision
         * anywhere: {@link #reserve()} is what decides, in one operation, and this exists so that a
         * test can say what it observed.
         *
         * @return the number of packets handed over and not yet handled
         */
        public int pending() {
            return this.pending.get();
        }

        /**
         * The place of one packet that waits for the offload thread, and the task that thread runs
         * for it: one object, so that a packet that can be let go of early costs the reading thread
         * no more than the task did.
         *
         * <p>A subclass adds what its {@code run} needs and begins it with
         * {@link Backlog#take(Waiting)}. The packet is taken out exactly once that way, or let go of
         * earlier by {@link Backlog#end()}; an empty place is all that an ended connection leaves in
         * the queue of a thread that is busy elsewhere.
         *
         * <p>The packet is written by the event loop that parks the place, by the offload thread
         * that takes from it, and by whichever thread ends the connection, and the link by the event
         * loop while the other two read it, so both are volatile. The packet is taken out with one
         * atomic exchange, because the offload thread that takes it for its listener and the event
         * loop that {@linkplain Backlog#reclaim reclaims} it can meet at one place, and the packet
         * must go to exactly one of them. A task that took its packet a moment before the connection
         * ended asks {@link Backlog#hasEnded()} afterwards, as it always did.
         *
         * @param <T> the type of what waits
         * @author Erik Pförtner
         * @see Backlog#park(Waiting)
         * @since 0.1.3
         */
        public abstract static class Waiting<T> implements Runnable {

            @SuppressWarnings("rawtypes")
            private static final AtomicReferenceFieldUpdater<Waiting, Object> PACKET =
                    AtomicReferenceFieldUpdater.newUpdater(Waiting.class, Object.class, "packet");

            @SuppressWarnings("rawtypes")
            private static final AtomicIntegerFieldUpdater<Waiting> SETTLED =
                    AtomicIntegerFieldUpdater.newUpdater(Waiting.class, "settled");

            private final boolean keptAfterTheEnd;

            private volatile int settled;

            // Typed as Object for the updater; only ever a T or null.
            private volatile @Nullable Object packet;

            private volatile @Nullable Waiting<?> next;

            /**
             * Creates the place of one packet.
             *
             * @param packet          the packet that will wait
             * @param keptAfterTheEnd whether the packet is still delivered after the connection has
             *                        ended, which is what a phase that declared delivery after close
             *                        asks for; such a place is never emptied by {@link Backlog#end()}
             */
            protected Waiting(final @NotNull T packet, final boolean keptAfterTheEnd) {
                this.packet = packet;
                this.keptAfterTheEnd = keptAfterTheEnd;
            }

            /**
             * Returns whether the packet of this place is delivered after its connection has ended.
             *
             * @return {@code true} for a packet of a phase that declared delivery after close
             */
            protected final boolean isKeptAfterTheEnd() {
                return this.keptAfterTheEnd;
            }

            // Takes the packet out, atomically: of several callers on different threads one gets it.
            /**
             * Called instead of {@link #run()} when the connection ended while this place still
             * waited for the offload thread and its packet is not kept for after the end: the place
             * gives back what it holds for the packet, on whichever thread ended the connection.
             * Never called for a place that ran or will run.
             *
             * @since 0.1.3
             */
            protected void skipped() {
            }

            // Decides, once, who deals with this place: the turn that runs it or the end that skips it.
            private boolean settle() {
                return SETTLED.compareAndSet(this, 0, 1);
            }

            @SuppressWarnings("unchecked")
            private @Nullable T claim() {
                return (T) PACKET.getAndSet(this, null);
            }
        }
    }
}
