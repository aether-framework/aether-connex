package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.bootstrap.Bootstrap;
import io.netty.bootstrap.ServerBootstrap;
import io.netty.buffer.ByteBuf;
import io.netty.channel.Channel;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelFactory;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;
import io.netty.channel.EventLoopGroup;
import io.netty.channel.FixedRecvByteBufAllocator;
import io.netty.channel.MultiThreadIoEventLoopGroup;
import io.netty.channel.ServerChannel;
import io.netty.channel.local.LocalAddress;
import io.netty.channel.local.LocalIoHandler;
import io.netty.util.concurrent.Future;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;

import java.util.Arrays;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

/**
 * A protocol test over two ends Netty connects in memory, each on a real event loop thread.
 *
 * <p>This is the tier for everything that is only true because more than one thread is involved.
 * Both ends are registered with an event loop group this class starts and shuts down, and the thread
 * running the test is not one of those loops - so a send made from the test thread really does cross
 * a thread boundary, a close really can arrive while a listener is running, and
 * {@link de.splatgames.aether.connex.ConnexChannel#install(io.netty.channel.Channel, ListenerFactory)}
 * really does refuse a call made from anywhere but the channel's own loop. None of that is
 * observable at {@link EmbeddedProtocolTest}, whose event loop answers every thread that it is the
 * event loop.
 *
 * <h2>Writing the test once and running it at every tier</h2>
 *
 * <p>{@link #connect(Protocol, ListenerFactory, ListenerFactory, int)}, {@link #acceptorSide()},
 * {@link #initiatorSide()} and {@link #awaitUntil(BooleanSupplier)} carry the same signatures on all
 * three tiers. A test body written against nothing else runs at each of them unchanged: put it in an
 * interface with {@code default} test methods, declare those four methods on that interface so its
 * default methods can call them, and give each tier a subclass with an empty body.
 *
 * <h2>A local connection does not fragment, and that is the point of asking</h2>
 *
 * <p>Netty's in-memory transport hands each written message to the peer as one read, and this
 * framework's frame encoder writes one buffer per packet. So a frame arrives whole here, every time,
 * and a test that hopes to have proved something about a split frame by running at this tier has
 * proved nothing. A real socket splits a frame whenever the kernel feels like it, which is to say
 * not on demand and not the same way twice.
 *
 * <p>{@link #fragmentEveryWriteInto(int...)} is how a split is asked for instead of hoped for: each
 * end is built with a stage at the head of its pipeline that cuts every outgoing frame into pieces
 * of the lengths the test named, in order, repeating until the frame is spent. Each piece is a
 * separate write. {@link #deliveriesToTheAcceptor()} and
 * {@link #deliveriesToTheInitiator()} say how many reads there were, which is what turns "the packet
 * still arrived" into a claim about a frame that really was delivered in pieces.
 *
 * <p>Every end this class builds, whether or not a split was ever asked for, switches off the
 * transport's own habit of gluing small buffers that are waiting together back into one read - a
 * habit that would otherwise turn sixteen back-to-back sends into anywhere from four to sixteen
 * reads depending on how far the event loop had got before it looked, and turn the two counters
 * above from an exact count into a guess. That is done from every connect rather than only when
 * {@link #fragmentEveryWriteInto(int...)} was called, which is what keeps "one per frame" true
 * always instead of true only in a test that happens to send one frame at a time.
 *
 * <h2>The tier accepts one connection</h2>
 *
 * <p>The stage each end is built with carries this test's own state - the delivery count, the
 * fragmentation pattern - and is not marked {@code @Sharable}, so it may sit in exactly one
 * pipeline. A second child accepted by the listening end before the first has closed would be
 * handed the same stage instance a second time and refused by Netty for it, closed with no report
 * to this class and none to the test. Nothing here builds a second child on purpose, but the limit
 * is real and worth stating rather than discovering: one {@link #connect} is one connection, and a
 * test that wants a second one closes the tier and connects again.
 *
 * <h2>Waiting for a packet</h2>
 *
 * <p>{@link #awaitUntil(BooleanSupplier)} blocks the test thread until the condition holds, waking
 * on every delivery either end receives and never sleeping for a fixed time in the hope that
 * something has happened by then. The bound it gives up after is a bound on failure, not a delay: a
 * passing test never spends it.
 *
 * <h2>Thread safety</h2>
 *
 * <p>The methods here belong to the thread running the test. The two connections
 * {@link #acceptorSide()} and {@link #initiatorSide()} hand out are the exception, because
 * {@link de.splatgames.aether.connex.api.connection.Connection} is usable from any thread and
 * remains so here.
 *
 * {@snippet lang=java :
 * // Written once, against the four methods every tier has.
 * interface GreetingConversation {
 *
 *     void connect(Protocol protocol, ListenerFactory acceptorListeners,
 *             ListenerFactory initiatorListeners, int maxFrameLength);
 *
 *     Connection acceptorSide();
 *
 *     Connection initiatorSide();
 *
 *     void awaitUntil(BooleanSupplier condition);
 *
 *     @Test
 *     default void aHelloIsAnsweredWithAGreeting() {
 *         Heard heard = new Heard();
 *         connect(Greetings.PROTOCOL,
 *                 (phase, connection) -> new Answering(connection),
 *                 (phase, connection) -> heard,
 *                 1024);
 *
 *         initiatorSide().send(new Hello("ada"));
 *
 *         awaitUntil(() -> heard.count() == 1);
 *         assertThat(heard.first()).isEqualTo("ada");
 *     }
 * }
 *
 * // Run at this tier. The other two are the same line with another base class.
 * class GreetingsOverALocalChannelTest extends LocalProtocolTest implements GreetingConversation {
 * }
 *
 * // And a test only this tier can write, because it asks for the split rather than hoping for one.
 * class SplitGreetingsTest extends LocalProtocolTest {
 *
 *     @Test
 *     void aFrameCutIntoThreesStillArrivesAsOnePacket() {
 *         fragmentEveryWriteInto(3);
 *         connect(Greetings.PROTOCOL, Greetings.ANSWERING, Greetings.HEARD, 1024);
 *
 *         initiatorSide().send(new Hello("ada"));
 *
 *         awaitUntil(() -> deliveriesToTheAcceptor() > 1);
 *     }
 * }
 * }
 *
 * @author Erik Pförtner
 * @see EmbeddedProtocolTest
 * @see SocketProtocolTest
 * @since 0.1.0
 */
public abstract class LocalProtocolTest {

    /**
     * What {@link #awaitBoundSeconds()} answers unless a subclass says otherwise.
     */
    private static final long DEFAULT_AWAIT_BOUND_SECONDS = 10L;

    /**
     * What {@link #lifecycleBoundSeconds()} answers unless a subclass says otherwise.
     */
    private static final long DEFAULT_LIFECYCLE_BOUND_SECONDS = 10L;

    /**
     * How long {@link #awaitUntil(BooleanSupplier)} waits between two looks at its condition when no
     * delivery has woken it in the meantime.
     *
     * <p>A delivery on either end wakes the wait immediately, so this is not how quickly a packet is
     * noticed. It is what keeps a condition that becomes true without a delivery - a write that
     * failed, a listener that ran on a thread of the test's own - from waiting out the whole bound.
     */
    private static final long RECHECK_MILLIS = 25L;

    /**
     * Distinguishes one test's in-memory address from another's, since Netty's registry of them is
     * shared by the whole virtual machine and every test in a run shares one.
     */
    private static final AtomicLong ADDRESSES = new AtomicLong();

    /**
     * What {@link #awaitUntil(BooleanSupplier)} waits on and what every delivery wakes.
     */
    private final Object arrivals = new Object();

    /**
     * The first failure a listener of either end raised, kept until {@link #closeTheTier()} raises
     * it.
     */
    private final ListenerFailures listenerFailures = new ListenerFailures();

    /**
     * What the accepting end turned out to be, filled in as that end is built.
     */
    private final End acceptor = new End();

    /**
     * What the initiating end turned out to be, filled in as that end is built.
     */
    private final End initiator = new End();

    /**
     * The loops both ends are registered with, or {@code null} until a connect has started them.
     */
    private @Nullable EventLoopGroup loops;

    /**
     * The listening end, closed after every test.
     */
    private @Nullable Channel server;

    /**
     * What the accepting end was installed from, held so that {@link #closeTheTier()} can stop the
     * threads an offloaded phase of it is handled on, or {@code null} until there has been a connect.
     */
    private @Nullable ConnexChannel acceptorInstaller;

    /**
     * What the initiating end was installed from, held for the same reason as the accepting end's,
     * or {@code null} until there has been a connect.
     */
    private @Nullable ConnexChannel initiatorInstaller;

    /**
     * The piece lengths every write is cut into, or {@code null} while frames are delivered whole.
     */
    private int @Nullable [] fragmentation;

    /**
     * Does nothing, and exists so that a subclass has something to call.
     *
     * <p>The tier holds nothing until {@link #connect(Protocol, ListenerFactory, ListenerFactory,
     * int)} is called from a test method, which is what lets one test choose a protocol another does
     * not, and what keeps a test that never connects from starting an event loop.
     */
    protected LocalProtocolTest() {
    }

    /**
     * Returns how long {@link #awaitUntil(BooleanSupplier)} waits before it reports a condition as
     * never having become true.
     *
     * <p>Ten seconds unless a subclass overrides this, which is the escape a conversation that
     * legitimately takes longer than that has: overriding one method rather than reimplementing the
     * wait this class already provides. A bound on failure rather than a delay, either way - a
     * passing test never spends it.
     *
     * @return the bound, in seconds, greater than zero
     */
    protected long awaitBoundSeconds() {
        return DEFAULT_AWAIT_BOUND_SECONDS;
    }

    /**
     * Returns how long a close, a bind, a connect or an event loop shutdown is given before this
     * class reports it as stuck.
     *
     * <p>Ten seconds unless a subclass overrides this, for the same reason
     * {@link #awaitBoundSeconds()} is overridable: a machine slow enough that ten seconds is not
     * always enough gets an escape that does not mean reimplementing this class.
     *
     * @return the bound, in seconds, greater than zero
     */
    protected long lifecycleBoundSeconds() {
        return DEFAULT_LIFECYCLE_BOUND_SECONDS;
    }

    /**
     * Cuts every write either end makes into pieces of the given lengths, from the next connect on.
     *
     * <p>The lengths are used in order and repeat until a write is spent, so a forty-byte frame
     * written with {@code fragmentEveryWriteInto(3, 1)} leaves as {@code 3, 1, 3, 1, ...} and a last
     * piece of whatever is left. Each piece is a separate write and arrives as a separate read, and
     * the count is what {@link #deliveriesToTheAcceptor()} and {@link #deliveriesToTheInitiator()}
     * report. The pattern starts again at its first length for every write rather than carrying on
     * across them, so what one packet is cut into does not depend on what was sent before it.
     *
     * <p>This is the only fragmentation that happens at this tier. Netty's in-memory transport
     * preserves every message boundary a writer chose, so a frame is delivered whole unless this
     * method has asked otherwise - which is exactly why a split has to be asked for here rather than
     * waited for, and why the pattern is the test's rather than the kernel's.
     *
     * <p>Every end this class builds already reads with an allocator too small for the transport's own
     * habit of gluing small buffers waiting together into a single read to be worth it, whether or not
     * this method was ever called, so the reads the peer sees here are exactly the pieces this pattern
     * cut. Nothing else about either end changes.
     *
     * <p>Called before {@link #connect(Protocol, ListenerFactory, ListenerFactory, int)}, because the
     * stage that does the cutting is what each end is built with, and an end that exists already has
     * a pipeline belonging to its own event loop.
     *
     * @param chunkLengths the piece lengths, in the order they are used, each at least one byte
     * @throws NullPointerException     if the array is {@code null}
     * @throws IllegalArgumentException if the array is empty or some length is not greater than zero
     * @throws IllegalStateException    if this tier is already connected
     */
    public final void fragmentEveryWriteInto(final int @NotNull ... chunkLengths) {
        Objects.requireNonNull(chunkLengths, "chunkLengths");
        if (this.loops != null) {
            throw new IllegalStateException("A fragmentation pattern is part of what each end is built with, "
                    + "so it is chosen before connect(...) rather than after it.");
        }
        if (chunkLengths.length == 0) {
            throw new IllegalArgumentException("A fragmentation pattern is the sequence of piece lengths every "
                    + "write is cut into and must name at least one length.");
        }
        for (final int length : chunkLengths) {
            if (length <= 0) {
                throw new IllegalArgumentException("A piece of a write is at least one byte long, and the "
                        + "pattern " + Arrays.toString(chunkLengths) + " names " + length + ".");
            }
        }
        this.fragmentation = chunkLengths.clone();
    }

    /**
     * Connects two ends that speak the given protocol to each other, and installs it into both.
     *
     * <p>The accepting end reads {@link PacketDirection#TO_ACCEPTOR} and the initiating end reads
     * {@link PacketDirection#TO_INITIATOR}. Each factory is asked once per declared phase while its
     * own end is being installed, on that end's event loop, exactly as
     * {@link de.splatgames.aether.connex.api.connection.ListenerFactory} documents.
     *
     * <p>Called once per test. A tier that is already connected refuses a second call rather than
     * quietly dropping the first conversation, which would leave the connections a test already
     * holds pointing at ends nothing reads any more.
     *
     * @param protocol           the definition both ends speak
     * @param acceptorListeners  what builds the accepting end's listener for each declared phase
     * @param initiatorListeners what builds the initiating end's listener for each declared phase
     * @param maxFrameLength     the largest frame either end accepts or sends, in bytes, from
     *                           {@code 1} through {@code 2097151}
     * @throws NullPointerException     if any argument is {@code null}, or if a factory answers
     *                                  {@code null} for some phase
     * @throws IllegalArgumentException if the frame limit is not greater than zero or is larger than
     *                                  the wire format's three-byte length prefix can spell, or if
     *                                  some phase's listener does not implement every listener
     *                                  interface that phase and direction was declared against
     * @throws IllegalStateException    if this tier is already connected
     * @throws AssertionError           if a bind, a connect or an install does not finish within
     *                                  {@link #lifecycleBoundSeconds()} seconds
     */
    public final void connect(final @NotNull Protocol protocol,
                              final @NotNull ListenerFactory acceptorListeners,
                              final @NotNull ListenerFactory initiatorListeners,
                              final int maxFrameLength) {
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(acceptorListeners, "acceptorListeners");
        Objects.requireNonNull(initiatorListeners, "initiatorListeners");
        if (this.loops != null) {
            throw new IllegalStateException("This tier is already connected. One test connects once, so that "
                    + "the connections it is holding stay the ones its packets travel over.");
        }
        // Both installers are built before anything is started, so a frame limit outside what the
        // wire format can spell is refused without an event loop having been started to refuse it.
        final ConnexChannel acceptingEnd =
                ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, maxFrameLength);
        final ConnexChannel initiatingEnd =
                ConnexChannel.forProtocol(protocol, PacketDirection.TO_INITIATOR, maxFrameLength);
        this.acceptorInstaller = acceptingEnd;
        this.initiatorInstaller = initiatingEnd;

        this.loops = new MultiThreadIoEventLoopGroup(2, LocalIoHandler.newFactory());
        final LocalAddress address =
                new LocalAddress("connex-testkit-" + ADDRESSES.incrementAndGet() + "-" + System.nanoTime());
        final CountDownLatch installed = new CountDownLatch(2);
        final AtomicReference<Throwable> refused = new AtomicReference<>();

        // Each end's stage reaches its pipeline through the bootstrap that opens the channel, which
        // is the one way in that names no slot: this tier's stages are not the framework's handlers
        // and PipelineSlots holds no constant for them, and the reserved user slot is the one name a
        // harness must leave alone for whatever a test puts there itself.
        // Both ends are opened as channels whose pipeline keeps the first failure that reaches its
        // tail, which is how a listener that throws fails the test from closeTheTier().
        final ChannelFactory<ServerChannel> acceptingChannels = ListenerFailures.RecordingLocalServerChannel::new;
        final ChannelFactory<Channel> initiatingChannels = ListenerFailures.RecordingLocalChannel::new;
        final long lifecycleBound = lifecycleBoundSeconds();
        this.server = awaited(new ServerBootstrap()
                .group(this.loops)
                .channelFactory(acceptingChannels)
                .childHandler(new Stage(this.acceptor, acceptingEnd, acceptorListeners, installed, refused))
                .bind(address), lifecycleBound);
        this.initiator.channel.set(awaited(new Bootstrap()
                .group(this.loops)
                .channelFactory(initiatingChannels)
                .handler(new Stage(this.initiator, initiatingEnd, initiatorListeners, installed, refused))
                .connect(address), lifecycleBound));

        awaitLatch(installed, "both ends to be installed into", lifecycleBound);
        rethrow(refused.get());
    }

    /**
     * Returns the handle onto the end that reads {@link PacketDirection#TO_ACCEPTOR}.
     *
     * @return the accepting end's connection
     * @throws IllegalStateException if this tier has not been connected yet
     */
    public final @NotNull Connection acceptorSide() {
        return requireConnected(this.acceptor.connection.get());
    }

    /**
     * Returns the handle onto the end that reads {@link PacketDirection#TO_INITIATOR}.
     *
     * @return the initiating end's connection
     * @throws IllegalStateException if this tier has not been connected yet
     */
    public final @NotNull Connection initiatorSide() {
        return requireConnected(this.initiator.connection.get());
    }

    /**
     * Returns how many separate deliveries the transport has made into the accepting end.
     *
     * <p>Exactly one per frame while frames are delivered whole, and exactly one per piece once
     * {@link #fragmentEveryWriteInto(int...)} has asked for a split - exact rather than an estimate,
     * because every end this class builds reads with an allocator too small for the transport's own
     * coalescing habit to combine two deliveries into one, whether or not a split was ever asked for.
     * This is what makes a split observable rather than assumed: a test that asks for one and then
     * reads this back has proved the frame really did arrive in pieces, and one that does not has
     * proved only that a packet arrived.
     *
     * @return the number of deliveries so far, which is zero right after {@link #connect} and before
     *         the first packet arrives
     * @throws IllegalStateException if this tier has not been connected yet
     */
    public final int deliveriesToTheAcceptor() {
        requireConnected(this.acceptor.connection.get());
        return this.acceptor.deliveries.get();
    }

    /**
     * Returns how many separate deliveries the transport has made into the initiating end.
     *
     * @return the number of deliveries so far, which is zero right after {@link #connect} and before
     *         the first packet arrives
     * @throws IllegalStateException if this tier has not been connected yet
     */
    public final int deliveriesToTheInitiator() {
        requireConnected(this.initiator.connection.get());
        return this.initiator.deliveries.get();
    }

    /**
     * Waits until the condition holds, waking on every delivery either end receives.
     *
     * <p>The method every tier answers to. Here it is a real wait, because both ends run on event
     * loop threads the test thread is not: the condition is looked at, and if it does not hold the
     * calling thread waits until a delivery wakes it and looks again. Nothing sleeps for a fixed
     * time in the hope that enough has happened by then, and a condition made true by something that
     * is not a delivery is still seen, because the wait looks again every twenty-five milliseconds
     * whether or not anything woke it.
     *
     * <p>Called from the thread running the test. A call made from an event loop is refused rather
     * than allowed to wait for a delivery that same loop would have to make, which would wait for
     * itself until the bound ran out.
     *
     * @param condition what the test is waiting to become true
     * @throws NullPointerException  if the condition is {@code null}
     * @throws IllegalStateException if this tier has not been connected yet, or if the call was made
     *                               on one of the two ends' event loops
     * @throws AssertionError        if the condition has not become true within
     *                               {@link #awaitBoundSeconds()} seconds, if the waiting thread is
     *                               interrupted, or, with that failure as its cause, if a listener
     *                               of either end failed while the condition was still false
     */
    public final void awaitUntil(final @NotNull BooleanSupplier condition) {
        Objects.requireNonNull(condition, "condition");
        requireConnected(this.acceptor.connection.get());
        requireNotOnAnEventLoop();
        final long awaitBound = awaitBoundSeconds();
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(awaitBound);
        synchronized (this.arrivals) {
            while (!condition.getAsBoolean()) {
                final Throwable failure = this.listenerFailures.take();
                if (failure != null) {
                    throw new AssertionError("The condition is still false, and a listener of this test failed "
                            + "while it was awaited; that failure is the cause below.", failure);
                }
                final long left = deadline - System.nanoTime();
                if (left <= 0L) {
                    throw new AssertionError("The condition was still false " + awaitBound
                            + " seconds after the wait began, over a connection that had delivered "
                            + this.acceptor.deliveries.get() + " time(s) to the accepting end and "
                            + this.initiator.deliveries.get() + " time(s) to the initiating end.");
                }
                try {
                    this.arrivals.wait(Math.min(RECHECK_MILLIS, TimeUnit.NANOSECONDS.toMillis(left) + 1L));
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError("The wait for a packet was interrupted.", interrupted);
                }
            }
        }
    }

    /**
     * Closes both ends and the listener, and shuts down the loops this tier started.
     *
     * <p>Runs after every test, including one that failed, and is safe on a tier that was never
     * connected. An event loop group left running would outlive the test that started it - its
     * threads are not daemon threads - so a shutdown that does not finish within
     * {@link #lifecycleBoundSeconds()} is reported rather than passed over.
     *
     * <p>So would the pool a protocol declaring a phase
     * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} is handled on,
     * which belongs to the protocol under test rather than to this tier and whose threads are not
     * daemon threads either. Both ends' pools are asked to stop here too, after both ends have been
     * closed, but this tier's loops are fully shut down before either pool's own shutdown is waited
     * for. Packets already handed to one of those threads are handled rather than dropped part-way
     * through, so a listener that was still running when the test ended does finish - but by then the
     * connection it was running for has already ended and its own loop is already gone, so whatever
     * that listener tries to write back is discarded rather than sent, the same way any other send
     * after close is, and a failure the listener raises after that point is discarded the same way
     * rather than reported here.
     *
     * <p>The first failure a listener of either end raised before its connection ended - an
     * assertion that did not hold inside it, or anything else it threw - is raised here last, as
     * itself. Before 0.1.1 it reached only Netty's log, and the test stayed green. A
     * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} and an
     * {@link java.io.IOException} of the transport are not kept: the first is the framework refusing
     * what a test sent on purpose, the second a connection the other end had already closed.
     *
     * <p>Every field this tier fills in while connecting is cleared before this method returns, so a
     * test class that runs more than one {@code @Test} method against one instance - which is what
     * {@code @TestInstance(PER_CLASS)} asks for and this tier does not refuse - finds the tier exactly
     * as unconnected as it was before the first connect of the run: no fragmentation pattern left
     * over from a test that asked for one, no delivery count carried into a test that never sent
     * anything, and a second connect accepted rather than refused as still in progress.
     *
     * @throws AssertionError if a close, the loop shutdown or the shutdown of an offloaded phase's
     *                        threads does not finish within {@link #lifecycleBoundSeconds()} seconds,
     *                        or if the closing thread is interrupted
     * @throws RuntimeException the first unchecked exception a listener of either end threw
     * @throws Error            the first error a listener of either end threw, such as a failed
     *                          assertion
     */
    @AfterEach
    protected final void closeTheTier() {
        try {
            closeEverything();
        } catch (final RuntimeException | Error leaving) {
            this.listenerFailures.attachTo(leaving);
            throw leaving;
        }
        this.listenerFailures.raise(null);
    }

    /**
     * Closes both ends, shuts down the loops and the offload threads and clears every field, which is
     * the whole of {@link #closeTheTier()} except raising a listener's failure.
     *
     * @throws AssertionError if a close or a shutdown does not finish within
     *                        {@link #lifecycleBoundSeconds()} seconds
     */
    private void closeEverything() {
        final long lifecycleBound = lifecycleBoundSeconds();
        try {
            close(this.initiator.channel.get(), lifecycleBound);
            close(this.acceptor.channel.get(), lifecycleBound);
            close(this.server, lifecycleBound);
        } finally {
            // Both pools are asked to stop before either is waited for, and before the loops are shut
            // down: a graceful shutdown sits through a quiet period before its last thread ends, and
            // asking twice first is what keeps one tier close from sitting through that period once
            // per end. Both ends have already been closed above, which is the order
            // ConnexChannel.shutdownOffloadedDelivery() asks for - a packet of an offloaded phase
            // arriving after its pool has begun stopping ends its own connection rather than being
            // handled, and by this point there is no connection left for one to arrive on.
            final Future<?> acceptorStopped = requestOffloadShutdown(this.acceptorInstaller);
            final Future<?> initiatorStopped = requestOffloadShutdown(this.initiatorInstaller);
            try {
                final EventLoopGroup started = this.loops;
                if (started != null) {
                    this.loops = null;
                    shutDown(started, lifecycleBound);
                }
            } finally {
                try {
                    awaitOffloadShutdown(acceptorStopped, "accepting", lifecycleBound);
                } finally {
                    try {
                        awaitOffloadShutdown(initiatorStopped, "initiating", lifecycleBound);
                    } finally {
                        this.server = null;
                        this.fragmentation = null;
                        this.acceptor.reset();
                        this.initiator.reset();
                        this.acceptorInstaller = null;
                        this.initiatorInstaller = null;
                    }
                }
            }
        }
    }

    /**
     * Asks one end's engine to stop the threads its offloaded phases are handled on.
     *
     * @param installer what that end was installed from, or {@code null} if there was no connect
     * @return the future that completes when those threads have ended, or {@code null} if there was
     *         nothing to ask
     */
    private static @Nullable Future<?> requestOffloadShutdown(final @Nullable ConnexChannel installer) {
        return installer == null ? null : installer.shutdownOffloadedDelivery();
    }

    /**
     * Waits for one end's offload threads to have ended and requires them to have done so.
     *
     * @param stopped      what {@link #requestOffloadShutdown(ConnexChannel)} answered, or
     *                     {@code null} if there was nothing to ask
     * @param end          which end is being waited for, for the report a reader gets when it is
     *                     stuck
     * @param boundSeconds how long to wait before reporting it as stuck
     * @throws AssertionError if the shutdown does not finish within the bound, or if the closing
     *                        thread is interrupted
     */
    private static void awaitOffloadShutdown(final @Nullable Future<?> stopped, final @NotNull String end,
                                             final long boundSeconds) {
        if (stopped == null) {
            return;
        }
        try {
            if (!stopped.await(boundSeconds, TimeUnit.SECONDS)) {
                throw new AssertionError("The threads the " + end + " end's offloaded phases were handled on "
                        + "were still running " + boundSeconds + " seconds after being shut down. They are not "
                        + "daemon threads, so every later test in this virtual machine would pay for them.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Shutting the " + end + " end's offloaded delivery down was interrupted.",
                    interrupted);
        }
    }

    /**
     * Wakes every thread waiting in {@link #awaitUntil(BooleanSupplier)}.
     *
     * <p>Called from an event loop, which is why it does no more than this: whether the condition a
     * test is waiting for now holds is the waiting thread's question, asked under the same monitor.
     */
    private void wakeWaiters() {
        synchronized (this.arrivals) {
            this.arrivals.notifyAll();
        }
    }

    /**
     * Refuses a wait made from one of the two ends' event loops.
     *
     * @throws IllegalStateException if the calling thread is one of the two ends' event loops
     */
    private void requireNotOnAnEventLoop() {
        for (final End end : new End[]{this.initiator, this.acceptor}) {
            final Channel channel = end.channel.get();
            if (channel != null && channel.eventLoop().inEventLoop()) {
                throw new IllegalStateException("A wait for a packet blocks the calling thread until a delivery "
                        + "makes its condition true, and this call was made on the event loop that would have to "
                        + "make that delivery. Wait from the thread running the test; a listener already runs "
                        + "after the packet it was waiting for has arrived.");
            }
        }
    }

    /**
     * Returns the channel a bind or a connect produced, having waited for it.
     *
     * @param future        the future the bootstrap answered with
     * @param boundSeconds  how long to wait before reporting it as stuck
     * @return the channel it opened
     * @throws AssertionError if the operation does not finish within the bound, or if the waiting
     *                        thread is interrupted
     */
    private static @NotNull Channel awaited(final @NotNull ChannelFuture future, final long boundSeconds) {
        try {
            if (!future.await(boundSeconds, TimeUnit.SECONDS)) {
                throw new AssertionError("An in-memory bind or connect did not finish within "
                        + boundSeconds + " seconds.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("A bind or a connect was interrupted.", interrupted);
        }
        return future.syncUninterruptibly().channel();
    }

    /**
     * Waits for a latch and reports what it was waiting for if it does not fall.
     *
     * @param latch        what is being waited for
     * @param what         what the latch stands for, named in the report
     * @param boundSeconds how long to wait before reporting it as stuck
     * @throws AssertionError if the latch does not fall within the bound, or if the waiting thread
     *                        is interrupted
     */
    private static void awaitLatch(final @NotNull CountDownLatch latch, final @NotNull String what,
                                   final long boundSeconds) {
        try {
            if (!latch.await(boundSeconds, TimeUnit.SECONDS)) {
                throw new AssertionError("Waited " + boundSeconds + " seconds for " + what + ".");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Waiting for " + what + " was interrupted.", interrupted);
        }
    }

    /**
     * Raises what an install recorded, if it recorded anything.
     *
     * <p>A refusal keeps its own type on the way out: a protocol built wrong is an
     * {@link IllegalArgumentException} whichever thread the install ran on, and a test asserting on
     * that must not be handed something else because the install happened on an event loop.
     *
     * @param failure what an install recorded, or {@code null} if both succeeded
     */
    private static void rethrow(final @Nullable Throwable failure) {
        if (failure == null) {
            return;
        }
        if (failure instanceof final RuntimeException refusal) {
            throw refusal;
        }
        if (failure instanceof final Error refusal) {
            throw refusal;
        }
        throw new AssertionError("Installing this protocol into one of the two ends failed.", failure);
    }

    /**
     * Returns what a test asked for, having refused a tier that has nothing to answer with.
     *
     * @param connected the field the caller read, which is {@code null} before a connect
     * @param <T>       what the caller asked for
     * @return that value, never {@code null}
     * @throws IllegalStateException if the tier has not been connected yet
     */
    private static <T> @NotNull T requireConnected(final @Nullable T connected) {
        if (connected == null) {
            throw new IllegalStateException("This tier has no connection yet. Call connect(protocol, "
                    + "acceptorListeners, initiatorListeners, maxFrameLength) from the test method first.");
        }
        return connected;
    }

    /**
     * Closes a channel this tier opened, and waits for it.
     *
     * @param channel      the channel to close, or {@code null} if it was never opened
     * @param boundSeconds how long to wait before reporting it as stuck
     * @throws AssertionError if the close does not finish within the bound, or if the closing
     *                        thread is interrupted
     */
    private static void close(final @Nullable Channel channel, final long boundSeconds) {
        if (channel == null) {
            return;
        }
        try {
            if (!channel.close().await(boundSeconds, TimeUnit.SECONDS)) {
                throw new AssertionError("Closing " + channel + " did not finish within "
                        + boundSeconds + " seconds.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Closing " + channel + " was interrupted.", interrupted);
        }
    }

    /**
     * Shuts down the loops this tier started and requires them to have ended.
     *
     * @param started      the group this tier started
     * @param boundSeconds how long to wait before reporting it as stuck
     * @throws AssertionError if the shutdown does not finish within the bound, or if the closing
     *                        thread is interrupted
     */
    private static void shutDown(final @NotNull EventLoopGroup started, final long boundSeconds) {
        try {
            if (!started.shutdownGracefully(0L, 0L, TimeUnit.MILLISECONDS)
                    .await(boundSeconds, TimeUnit.SECONDS)) {
                throw new AssertionError("The event loops this tier started were still running "
                        + boundSeconds + " seconds after being shut down. Their threads are not "
                        + "daemon threads, so every later test in this virtual machine would pay for them.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Shutting the event loops down was interrupted.", interrupted);
        }
    }

    /**
     * What one end of the conversation turned out to be, filled in as that end is built.
     *
     * <p>Each field is written on that end's event loop and read from the thread running the test,
     * which is why none of them is a plain field.
     */
    private static final class End {

        /**
         * The channel, set as soon as this end exists.
         */
        private final AtomicReference<Channel> channel = new AtomicReference<>();

        /**
         * The handle the install answered with.
         */
        private final AtomicReference<Connection> connection = new AtomicReference<>();

        /**
         * How many separate deliveries the transport has made into this end.
         */
        private final AtomicInteger deliveries = new AtomicInteger();

        /**
         * Clears every field back to how it read before
         * {@link LocalProtocolTest#connect(Protocol, ListenerFactory, ListenerFactory, int)} ever ran,
         * so a second connect on the same instance - which {@code @TestInstance(PER_CLASS)} makes
         * possible - finds this end exactly as unconnected as the first one did.
         */
        private void reset() {
            this.channel.set(null);
            this.connection.set(null);
            this.deliveries.set(0);
        }
    }

    /**
     * Everything this tier adds to one end: the install itself, the delivery count, the wake and,
     * when a test asked for one, the split.
     *
     * <p>It reaches the pipeline through the bootstrap that opens the channel rather than through a
     * named install, and it is therefore the first handler in that pipeline - which is where an
     * outbound write has to be caught to be cut up, and where an inbound delivery is still what the
     * transport made rather than what the frame decoder cut out of it.
     *
     * <p>The wake is fired on a read completion rather than on a read. A read completion is announced
     * from the head only once every message of that batch has traveled the whole pipeline, so by the
     * time it arrives here the listener a test is waiting on has already run - which is the whole
     * point of waking a waiting thread at all.
     */
    private final class Stage extends ChannelDuplexHandler {

        /**
         * Where this end's channel and connection are left for the test thread to read.
         */
        private final End end;

        /**
         * The installer for this end's direction.
         */
        private final ConnexChannel installer;

        /**
         * What builds this end's listener for each declared phase.
         */
        private final ListenerFactory listeners;

        /**
         * The latch both ends count down once they have been installed into, or have refused to be.
         */
        private final CountDownLatch installed;

        /**
         * Where a refusal is recorded for the connecting thread to raise.
         */
        private final AtomicReference<Throwable> refused;

        /**
         * The piece lengths every write is cut into, or {@code null} while frames are written whole.
         */
        private final int @Nullable [] pattern;

        /**
         * Remembers what this end is to become.
         *
         * @param end       where this end's channel and connection are left
         * @param installer the installer for this end's direction
         * @param listeners what builds this end's listener for each declared phase
         * @param installed the latch both ends count down
         * @param refused   where a refusal is recorded
         */
        private Stage(final @NotNull End end,
                      final @NotNull ConnexChannel installer,
                      final @NotNull ListenerFactory listeners,
                      final @NotNull CountDownLatch installed,
                      final @NotNull AtomicReference<Throwable> refused) {
            this.end = end;
            this.installer = installer;
            this.listeners = listeners;
            this.installed = installed;
            this.refused = refused;
            this.pattern = LocalProtocolTest.this.fragmentation;
        }

        /**
         * Takes the transport's own read allocation down to a byte, always.
         *
         * <p>Not only when a split was asked for: the default allocator guesses how big the next
         * read will be from how big the last one was, and once it guesses bigger than what is
         * actually queued it glues several deliveries that arrived close together into one read - a
         * coalescing habit that has nothing to do with the message boundaries a write chose, only
         * with how far the event loop had got before it looked. Left in place, that would make
         * {@link #deliveriesToTheAcceptor()} and {@link #deliveriesToTheInitiator()} an estimate that
         * depends on timing rather than the exact count both document, and it would still be the
         * habit a chosen split has to defeat once one is asked for. Turning it off from every connect,
         * whether or not a pattern was named, is what keeps both true unconditionally rather than
         * only in whichever test happened to send one frame at a time.
         *
         * @param ctx this stage's own position in the pipeline, never handed outside this class
         */
        @Override
        public void handlerAdded(final @NotNull ChannelHandlerContext ctx) {
            ctx.channel().config().setRecvByteBufAllocator(new FixedRecvByteBufAllocator(1));
        }

        /**
         * Installs the protocol now that this end is registered and has a peer to answer with.
         *
         * <p>This runs on the end's own event loop, which is where an install belongs, and it is the
         * first moment a channel has both - a bootstrap's handler is added before the connect, and a
         * channel with no peer address yet is one an install refuses. A refusal is recorded rather
         * than thrown into a loop that has nobody to report it to, and the latch falls either way so
         * that a connect fails with the reason rather than with a timeout.
         *
         * @param ctx this stage's own position in the pipeline, never handed outside this class
         */
        @Override
        public void channelActive(final @NotNull ChannelHandlerContext ctx) {
            try {
                this.end.channel.set(ctx.channel());
                LocalProtocolTest.this.listenerFailures.watch(ctx.channel());
                this.end.connection.set(this.installer.install(ctx.channel(), this.listeners));
            } catch (final Throwable failure) {
                this.refused.compareAndSet(null, failure);
            } finally {
                this.installed.countDown();
            }
            ctx.fireChannelActive();
        }

        /**
         * Counts a delivery of bytes and passes it on untouched.
         *
         * @param ctx     this stage's own position in the pipeline, never handed outside this class
         * @param message what the transport delivered
         */
        @Override
        public void channelRead(final @NotNull ChannelHandlerContext ctx, final @NotNull Object message) {
            if (message instanceof ByteBuf) {
                this.end.deliveries.incrementAndGet();
            }
            ctx.fireChannelRead(message);
        }

        /**
         * Wakes a waiting test now that every packet this read carried has been dispatched.
         *
         * @param ctx this stage's own position in the pipeline, never handed outside this class
         */
        @Override
        public void channelReadComplete(final @NotNull ChannelHandlerContext ctx) {
            ctx.fireChannelReadComplete();
            wakeWaiters();
        }

        /**
         * Wakes a waiting test now that this end has closed, so that a test waiting on a close is
         * not left waiting out the bound.
         *
         * @param ctx this stage's own position in the pipeline, never handed outside this class
         */
        @Override
        public void channelInactive(final @NotNull ChannelHandlerContext ctx) {
            ctx.fireChannelInactive();
            wakeWaiters();
        }

        /**
         * Writes one frame as several when a split was asked for, and passes everything else along.
         *
         * <p>The last piece carries the caller's own promise and the ones before it carry promises of
         * this stage's own, so a write is reported as done once its last piece has left rather than
         * once its first has.
         *
         * @param ctx     this stage's own position in the pipeline, never handed outside this class
         * @param message the frame the encoder produced, or something another handler wrote
         * @param promise the promise the write is reported through
         */
        @Override
        public void write(final @NotNull ChannelHandlerContext ctx,
                          final @NotNull Object message,
                          final @NotNull ChannelPromise promise) {
            final int[] pieces = this.pattern;
            if (pieces == null || !(message instanceof final ByteBuf bytes) || !bytes.isReadable()) {
                ctx.write(message, promise);
                return;
            }
            try {
                int next = 0;
                while (bytes.isReadable()) {
                    final int size = Math.min(pieces[next], bytes.readableBytes());
                    next = (next + 1) % pieces.length;
                    final ByteBuf piece = bytes.readRetainedSlice(size);
                    if (bytes.isReadable()) {
                        ctx.write(piece);
                    } else {
                        ctx.write(piece, promise);
                    }
                }
            } finally {
                bytes.release();
            }
        }
    }
}
