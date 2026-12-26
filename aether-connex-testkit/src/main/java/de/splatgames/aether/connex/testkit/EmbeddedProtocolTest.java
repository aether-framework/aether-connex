package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.Future;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;

import java.nio.channels.ClosedChannelException;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/**
 * A protocol test over two embedded channels, run start to finish on the thread that calls it.
 *
 * <p>This is the tier with a whole pipeline - framing, dispatch and a listener of yours - and no
 * transport, no bind and no connect. It starts no thread of its own to carry a packet across: for a
 * phase declared
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#EVENT_LOOP}, one handed to
 * {@link de.splatgames.aether.connex.api.connection.Connection#send(de.splatgames.aether.connex.api.packet.Packet)}
 * from the test has been encoded, framed, carried across, decoded and given to the peer's listener
 * by the time that call returns, so a test at this tier cannot hang waiting for a packet. One sent
 * from inside a listener towards an end that is itself still inside a listener is held until that
 * listener has returned and is delivered then, before the outermost {@code send} returns - which is
 * the order the other two tiers deliver in, because an end handles one read at a time. A listener
 * that throws fails the test from {@link #closeTheTier()}, at every tier, and a refusal by the
 * framework itself, a {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException},
 * does not, because a test provokes that on purpose. None of the first part holds for a phase declared
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD}: what carries such a
 * packet is a real background thread of the protocol under test's own offload pool, not this tier,
 * and a listener's failure on that thread lands in the pool's own thread first and is only found
 * here once {@link #closeTheTier()} has stopped that pool and looked, so a test of such a phase can
 * wait, and does, in {@code TierOffloadShutdownTest}.
 *
 * <p>The one thread this tier can have of its own is not the transport's: a protocol under
 * test that declares a phase
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} is handled off the
 * loop wherever it is installed, including here, on threads that are not daemon threads.
 * {@link #closeTheTier()} stops them after every test, so a suite that tests such a protocol at this
 * tier does not accumulate them.
 *
 * <h2>Writing the test once and running it at every tier</h2>
 *
 * <p>The four methods below - {@link #connect(Protocol, ListenerFactory, ListenerFactory, int)},
 * {@link #acceptorSide()}, {@link #initiatorSide()} and {@link #awaitUntil(BooleanSupplier)} - carry
 * the same signatures on {@link LocalProtocolTest} and {@link SocketProtocolTest}. A test body
 * written against nothing else runs at all three tiers unchanged: put it in an interface with
 * {@code default} test methods, declare those four methods on that interface so its default methods
 * can call them, and give each tier a subclass with an empty body. Which base class a subclass
 * extends is the whole of the difference between the three runs.
 *
 * <h2>The two ends are relayed by hand, because Netty wires none</h2>
 *
 * <p>{@link LocalProtocolTest} and {@link SocketProtocolTest} get two connected ends from Netty. An
 * {@link io.netty.channel.embedded.EmbeddedChannel} has no peer at all: what it writes goes into a
 * queue of its own, and what it reads is whatever a caller pushed into it. So this class carries the
 * bytes itself: each end is built with a stage at the head of its pipeline that hands every write
 * straight to the other end as an inbound read. The relay runs on the calling thread and delivers a write as it
 * is written rather than when it is flushed, because there is nothing between the two ends to buffer
 * it - with one exception: a write that arrives while the other end is still handling a read it
 * relayed, which happens when a listener answers an answer, waits in order until that read has
 * returned. Handing it over at once would start a second read inside the first, which a real
 * transport never does and which the framing layer refuses. A close crosses too: closing one end
 * closes the other, as a transport would.
 *
 * <h2>What this tier cannot show</h2>
 *
 * <p>{@code EmbeddedEventLoop.inEventLoop()} answers {@code true} for every thread that ever asks
 * it. {@link de.splatgames.aether.connex.ConnexChannel#install(io.netty.channel.Channel, ListenerFactory)}
 * and {@link de.splatgames.aether.connex.ConnexChannel#uninstall(io.netty.channel.Channel)} both
 * refuse a call made from a thread that is not the channel's event loop, and at this tier that
 * refusal can never fire, from any thread, however the test arranges the call. A test that means to
 * exercise it is testing nothing here and belongs at {@link LocalProtocolTest}, whose ends run on
 * real event loop threads the test thread is not. The same goes for what is only true because two
 * threads are involved and neither of them is this tier's own offload pool: cross-thread send
 * ordering, a close that arrives while a listener is running on the event loop, a phase read from
 * off the loop. A protocol under test that declares
 * {@link de.splatgames.aether.connex.api.protocol.DispatchMode#ORDERED_OFFLOAD} does involve two
 * threads even here, as described above, and that much this tier can show.
 *
 * <p>This tier also produces no fragmentation. One write is one read, and the peer's frame decoder
 * is never handed half a length prefix. {@link LocalProtocolTest#fragmentEveryWriteInto(int...)} is
 * where a chosen split is asked for.
 *
 * <h2>Thread safety</h2>
 *
 * <p>None, deliberately. Every method here belongs to the thread running the test, and the tier
 * starts no other to run them on. Two threads driving one instance would be two threads driving one
 * {@link io.netty.channel.embedded.EmbeddedChannel}, which is not a thing Netty supports.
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
 * class GreetingsOverAnEmbeddedChannelTest extends EmbeddedProtocolTest
 *         implements GreetingConversation {
 * }
 * }
 *
 * @author Erik Pförtner
 * @see LocalProtocolTest
 * @see SocketProtocolTest
 * @since 0.1.0
 */
public abstract class EmbeddedProtocolTest {

    /**
     * How long {@link #closeTheTier()} gives the threads of an offloaded phase to end before it
     * reports them as stuck.
     *
     * <p>A constant rather than an overridable method, unlike the bounds the other two tiers carry:
     * nothing at this tier waits for a packet, so this is the only bound it has, and it is a bound on
     * a failure rather than a delay a passing test pays.
     */
    private static final long OFFLOAD_SHUTDOWN_BOUND_SECONDS = 10L;

    /**
     * The end that reads {@link PacketDirection#TO_ACCEPTOR}, or {@code null} until
     * {@link #connect(Protocol, ListenerFactory, ListenerFactory, int)} has run.
     */
    private @Nullable EmbeddedChannel acceptorChannel;

    /**
     * The end that reads {@link PacketDirection#TO_INITIATOR}, or {@code null} until
     * {@link #connect(Protocol, ListenerFactory, ListenerFactory, int)} has run.
     */
    private @Nullable EmbeddedChannel initiatorChannel;

    /**
     * The handle onto the accepting end, or {@code null} until there is one.
     */
    private @Nullable Connection acceptor;

    /**
     * The handle onto the initiating end, or {@code null} until there is one.
     */
    private @Nullable Connection initiator;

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
     * How many deliveries are currently in progress on the calling thread, so that a listener
     * running inside one of them cannot re-enter {@link #awaitUntil(BooleanSupplier)} and mistake a
     * call it is itself blocking for one that will eventually return.
     *
     * <p>A count rather than a flag: a listener that answers a packet by sending one back triggers
     * a relay of its own before the delivery it was called from has finished, and a flag would be
     * cleared by that inner call while the outer one is still in progress.
     */
    private int deliveriesInProgress;

    /**
     * The first failure a listener of either end raised, kept until {@link #closeTheTier()} raises
     * it.
     */
    private final ListenerFailures listenerFailures = new ListenerFailures();

    /**
     * Does nothing, and exists so that a subclass has something to call.
     *
     * <p>The tier holds nothing until {@link #connect(Protocol, ListenerFactory, ListenerFactory,
     * int)} is called from a test method, which is what lets one test choose a protocol another does
     * not.
     */
    protected EmbeddedProtocolTest() {
    }

    /**
     * Builds two ends that speak the given protocol to each other, and installs it into both.
     *
     * <p>The accepting end reads {@link PacketDirection#TO_ACCEPTOR} and the initiating end reads
     * {@link PacketDirection#TO_INITIATOR}, which is the same pairing a server and a client have on
     * a real connection. Each factory is asked once per declared phase while its own end is being
     * installed, exactly as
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
     */
    public final void connect(final @NotNull Protocol protocol,
                              final @NotNull ListenerFactory acceptorListeners,
                              final @NotNull ListenerFactory initiatorListeners,
                              final int maxFrameLength) {
        Objects.requireNonNull(protocol, "protocol");
        Objects.requireNonNull(acceptorListeners, "acceptorListeners");
        Objects.requireNonNull(initiatorListeners, "initiatorListeners");
        if (this.acceptorChannel != null) {
            throw new IllegalStateException("This tier is already connected. One test connects once, so that "
                    + "the connections it is holding stay the ones its packets travel over.");
        }

        // Both installers are built before anything at this tier exists, exactly as the other two
        // tiers do it: a frame limit outside what the wire format can spell is refused before either
        // channel is built, so a refused connect leaves this tier looking exactly as it did before
        // the call rather than half updated - a channel assigned with no connection to match it.
        final ConnexChannel acceptingInstaller =
                ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, maxFrameLength);
        final ConnexChannel initiatingInstaller =
                ConnexChannel.forProtocol(protocol, PacketDirection.TO_INITIATOR, maxFrameLength);

        // Each end is built with its relay rather than having one put in afterwards: a handler an
        // EmbeddedChannel is constructed with is the first thing in its pipeline, which is where an
        // outbound write has to be caught, and neither end exists to be pointed at until both do.
        final Relay towardsTheInitiator = new Relay();
        final Relay towardsTheAcceptor = new Relay();
        final EmbeddedChannel accepting = new EmbeddedChannel(towardsTheInitiator);
        final EmbeddedChannel initiating = new EmbeddedChannel(towardsTheAcceptor);
        towardsTheInitiator.deliverTo(initiating);
        towardsTheAcceptor.deliverTo(accepting);
        this.acceptorChannel = accepting;
        this.initiatorChannel = initiating;
        this.acceptorInstaller = acceptingInstaller;
        this.initiatorInstaller = initiatingInstaller;
        this.acceptor = acceptingInstaller.install(accepting, acceptorListeners);
        this.listenerFailures.watch(accepting);
        this.initiator = initiatingInstaller.install(initiating, initiatorListeners);
        this.listenerFailures.watch(initiating);
    }

    /**
     * Returns the handle onto the end that reads {@link PacketDirection#TO_ACCEPTOR}.
     *
     * @return the accepting end's connection
     * @throws IllegalStateException if this tier has not been connected yet
     */
    public final @NotNull Connection acceptorSide() {
        return requireConnected(this.acceptor);
    }

    /**
     * Returns the handle onto the end that reads {@link PacketDirection#TO_INITIATOR}.
     *
     * @return the initiating end's connection
     * @throws IllegalStateException if this tier has not been connected yet
     */
    public final @NotNull Connection initiatorSide() {
        return requireConnected(this.initiator);
    }

    /**
     * Runs whatever either end has queued and then requires the condition to hold.
     *
     * <p>The method every tier answers to, and the one whose meaning this tier changes most. Nothing
     * here runs on a thread of its own: a packet was delivered to the peer's listener inside the
     * {@code send} that produced it, before that call returned. So there is nothing left to wait
     * for, and a wait would be a wait for a thread that does not exist. What is left is the queue an
     * end's own event loop holds for work a handler asked to run later, which this drains on both
     * ends before it looks.
     *
     * <p>A condition that is still false is therefore reported immediately rather than after a
     * timeout, because no amount of waiting at this tier would change it. If a listener of either end
     * has failed by then, that failure is the cause of the report, because it is most likely why the
     * condition is false. A condition that is only
     * true once two threads have got out of each other's way belongs at {@link LocalProtocolTest} or
     * {@link SocketProtocolTest}, where a wait means something.
     *
     * @param condition what the test is waiting to become true
     * @throws NullPointerException  if the condition is {@code null}
     * @throws IllegalStateException if this tier has not been connected yet, or if this call was
     *                               made from inside a delivery this tier is still making
     * @throws AssertionError        if the condition is false once both ends have run their queued
     *                               work, with the first failure of a listener of either end as its
     *                               cause if there was one
     */
    public final void awaitUntil(final @NotNull BooleanSupplier condition) {
        Objects.requireNonNull(condition, "condition");
        final EmbeddedChannel accepting = requireConnected(this.acceptorChannel);
        final EmbeddedChannel initiating = requireConnected(this.initiatorChannel);
        if (this.deliveriesInProgress > 0) {
            throw new IllegalStateException("A wait for a packet blocks until a delivery makes its condition "
                    + "true, and this call was made from inside a delivery this tier is still making - there is "
                    + "no other thread here to finish it, only this call's own return. Wait from the thread "
                    + "running the test; a listener already runs after the packet it was waiting for has "
                    + "arrived, at every tier.");
        }
        accepting.runPendingTasks();
        initiating.runPendingTasks();
        if (!condition.getAsBoolean()) {
            final Throwable failure = this.listenerFailures.take();
            if (failure != null) {
                throw new AssertionError("The condition is false, and a listener of this test failed before it "
                        + "was asked; that failure is the cause below.", failure);
            }
            throw new AssertionError("The condition is false and nothing at this tier will make it true: an "
                    + "embedded channel has no thread of its own, so every packet this test sent had already "
                    + "reached the peer's listener before send returned. If the condition needs two threads to "
                    + "have got out of each other's way, run the same test over LocalProtocolTest or "
                    + "SocketProtocolTest instead.");
        }
    }

    /**
     * Closes both ends and releases whatever either of them was still holding.
     *
     * <p>Runs after every test, including one that failed, and is safe on a tier that was never
     * connected. This tier starts no event loop thread - an embedded channel runs on the caller's -
     * so there is none to shut down and none that can be left running by a test that threw.
     *
     * <p>What there can be is the pool a protocol declaring an offloaded phase is handled on, which
     * belongs to the protocol under test rather than to this tier and whose threads are not daemon
     * threads. Both ends' pools are stopped here, before either end is closed, and this method waits
     * for their threads to have ended rather than only asking - a shutdown that has not finished
     * within ten seconds is reported rather than passed over, because a pool left running would
     * outlive the test that started it and every later test in the same virtual machine would pay
     * for it. Packets already handed to one of those threads are handled rather than dropped
     * part-way through, so a listener that was still running when the test ended has finished, and
     * whatever it did to either end's pipeline has already happened, by the time either end is
     * closed.
     *
     * <p>Stopping the pools ahead of closing the ends trades against
     * {@link de.splatgames.aether.connex.ConnexChannel#shutdownOffloadedDelivery()}'s own guidance
     * to close connections first, which exists there so that a packet still in flight when a real
     * connection's pool is stopped ends that connection rather than being handled against nothing.
     * Nothing reaches either end of this tier once its own test method has returned unless a
     * listener sends it, so there is no such packet in flight here for the order to protect against,
     * and putting the pools first is what lets the exception below actually be found.
     *
     * <p>An exception recorded in either end's pipeline and never claimed by anything is raised
     * here rather than dropped, which is how a frame refused on its way in, or a listener of an
     * offloaded phase that fails after this method has already begun, reaches a report at all:
     * stopping the pools first is what guarantees such a listener has already run, and whatever it
     * did to record an exception has already happened, before either end is asked whether it is
     * carrying one.
     *
     * <p>The first failure a listener of either end raised - an assertion that did not hold inside
     * it, or anything else it threw - is raised here last, as itself, once both ends are closed.
     * Before 0.1.1 such a failure was caught by the relay and dropped, and the test stayed green. A
     * {@link de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException} is not kept,
     * because it is the framework refusing what a test sent on purpose.
     *
     * <p>Every field this tier fills in while connecting is cleared before this method returns, so a
     * test class that runs more than one {@code @Test} method against one instance - which is what
     * {@code @TestInstance(PER_CLASS)} asks for and this tier does not refuse - finds the tier exactly
     * as unconnected as it was before the first {@link #connect(Protocol, ListenerFactory,
     * ListenerFactory, int)} of the run, rather than still holding a channel or a connection nothing
     * reads any more.
     *
     * @throws AssertionError if the threads of an offloaded phase have not ended within ten
     *                        seconds, or if the closing thread is interrupted while it waits for them
     * @throws RuntimeException the first unchecked exception a listener of either end threw
     * @throws Error            the first error a listener of either end threw, such as a failed
     *                          assertion
     */
    @AfterEach
    protected final void closeTheTier() {
        try {
            closeBothEnds();
        } catch (final RuntimeException | Error leaving) {
            this.listenerFailures.attachTo(leaving);
            throw leaving;
        }
        this.listenerFailures.raise(null);
    }

    /**
     * Stops the offload threads, closes both ends and clears every field, which is the whole of
     * {@link #closeTheTier()} except raising a listener's failure.
     *
     * @throws AssertionError if the threads of an offloaded phase have not ended within ten seconds
     */
    private void closeBothEnds() {
        final EmbeddedChannel accepting = this.acceptorChannel;
        final EmbeddedChannel initiating = this.initiatorChannel;
        try {
            stopOffloadedDelivery();
        } finally {
            try {
                if (accepting != null) {
                    accepting.finishAndReleaseAll();
                }
            } finally {
                try {
                    if (initiating != null) {
                        initiating.finishAndReleaseAll();
                    }
                } finally {
                    this.acceptorChannel = null;
                    this.initiatorChannel = null;
                    this.acceptor = null;
                    this.initiator = null;
                    this.acceptorInstaller = null;
                    this.initiatorInstaller = null;
                    this.deliveriesInProgress = 0;
                }
            }
        }
    }

    /**
     * Stops the threads both ends' offloaded phases were handled on and requires them to have ended.
     *
     * <p>Both ends are asked to stop before either is waited for. A graceful shutdown sits through a
     * quiet period before its last thread ends, and asking twice first is what keeps one tier close
     * from sitting through that period once per end.
     *
     * @throws AssertionError if either shutdown does not finish within ten seconds, or if the
     *                        closing thread is interrupted
     */
    private void stopOffloadedDelivery() {
        final Future<?> acceptorStopped = requestOffloadShutdown(this.acceptorInstaller);
        final Future<?> initiatorStopped = requestOffloadShutdown(this.initiatorInstaller);
        try {
            awaitOffloadShutdown(acceptorStopped, "accepting");
        } finally {
            awaitOffloadShutdown(initiatorStopped, "initiating");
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
     * Waits for one end's offload threads to have ended and reports them if they have not.
     *
     * @param stopped what {@link #requestOffloadShutdown(ConnexChannel)} answered, or {@code null} if
     *                there was nothing to ask
     * @param end     which end is being waited for, for the report a reader gets when it is stuck
     * @throws AssertionError if the shutdown does not finish within ten seconds, or if the closing
     *                        thread is interrupted
     */
    private static void awaitOffloadShutdown(final @Nullable Future<?> stopped, final @NotNull String end) {
        if (stopped == null) {
            return;
        }
        try {
            if (!stopped.await(OFFLOAD_SHUTDOWN_BOUND_SECONDS, TimeUnit.SECONDS)) {
                throw new AssertionError("The threads the " + end + " end's offloaded phases were handled on "
                        + "were still running " + OFFLOAD_SHUTDOWN_BOUND_SECONDS + " seconds after being shut "
                        + "down. They are not daemon threads, so every later test in this virtual machine "
                        + "would pay for them.");
            }
        } catch (final InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Shutting the " + end + " end's offloaded delivery down was interrupted.",
                    interrupted);
        }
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
     * Hands every write at the head of one end's pipeline to the other end as an inbound read.
     *
     * <p>The stage sits ahead of the framing handlers on the outbound side, so what it is given is a
     * whole frame the encoder has already produced, and it hands the buffer over rather than copying
     * it: the peer's pipeline owns it from that moment and its frame decoder is what releases it.
     * A peer that has closed is answered the way a real transport answers one, with a failed write
     * and a released buffer, rather than with a leak.
     *
     * <p>A write that arrives while the peer is still handling a frame this relay handed it - a
     * listener of the peer answered, and a listener of this end answered that answer - is not handed
     * over at once. It waits in order and is delivered when the peer's read has returned, before the
     * outermost write returns. Handing it over at once would start a read inside a read, which the
     * framing layer refuses and which a transport never does: there, an end handles one read at a
     * time, and this is the order the other two tiers deliver in.
     *
     * <p>Not {@code static}: it counts a delivery against this tier's own
     * {@link EmbeddedProtocolTest#deliveriesInProgress} for as long as the peer's pipeline is running
     * because of it, which is what lets {@link #awaitUntil(BooleanSupplier)} refuse a call made from
     * inside one.
     */
    private final class Relay extends ChannelOutboundHandlerAdapter {

        /**
         * Whether the peer is still handling a frame this relay handed it.
         */
        private boolean delivering;

        /**
         * The writes that arrived while {@link #delivering} was set, in the order they arrived.
         */
        private final ArrayDeque<Pending> waiting = new ArrayDeque<>();

        /**
         * The other end, or {@code null} until both ends exist and each has been pointed at the
         * other. An end is registered and active from the moment it was constructed, so the only
         * moment this is {@code null} is between the two constructor calls, when nothing has written.
         */
        private @Nullable EmbeddedChannel peer;

        /**
         * Points this stage at the end it delivers to.
         *
         * @param other the other end of the conversation
         */
        private void deliverTo(final @NotNull EmbeddedChannel other) {
            this.peer = other;
        }

        /**
         * Delivers a written frame to the peer, or passes anything that is not bytes along.
         *
         * @param ctx     this stage's own position in the pipeline, never handed outside this class
         * @param message the frame the encoder produced, or something another handler wrote
         * @param promise the promise the write is reported through
         */
        @Override
        public void write(final @NotNull ChannelHandlerContext ctx,
                          final @NotNull Object message,
                          final @NotNull ChannelPromise promise) {
            final EmbeddedChannel other = this.peer;
            if (other == null || !(message instanceof final ByteBuf bytes)) {
                ctx.write(message, promise);
                return;
            }
            if (this.delivering) {
                this.waiting.add(new Pending(bytes, promise));
                return;
            }
            this.delivering = true;
            EmbeddedProtocolTest.this.deliveriesInProgress++;
            try {
                deliver(other, bytes, promise);
                Pending next;
                while ((next = this.waiting.poll()) != null) {
                    deliver(other, next.bytes(), next.promise());
                }
            } finally {
                this.delivering = false;
                EmbeddedProtocolTest.this.deliveriesInProgress--;
                Pending abandoned;
                while ((abandoned = this.waiting.poll()) != null) {
                    abandoned.bytes().release();
                    abandoned.promise().tryFailure(new ClosedChannelException());
                }
            }
        }

        /**
         * Hands one frame to the peer as an inbound read.
         *
         * <p>A peer that has closed is answered the way a real transport answers one, with a failed
         * write and a released buffer.
         *
         * <p>What the peer's read throws has already been answered in full by the peer's own
         * pipeline: its dispatcher fired it and closed the peer before this call unwound, which is
         * what let the peer's {@code writeInbound} throw it here. It is the peer's failure, not this
         * end's, so it is not reported onto this end's pipeline - only the write this end attempted
         * is failed. A listener's failure among them has already been kept by the recorder behind the
         * peer's dispatcher, for {@link #closeTheTier()} to raise; it is recorded here too, for a
         * throwable that went past that recorder, and the record keeps only the first.
         *
         * @param other   the peer
         * @param bytes   the frame
         * @param promise the promise of the write that carried it
         */
        private void deliver(final @NotNull EmbeddedChannel other,
                             final @NotNull ByteBuf bytes,
                             final @NotNull ChannelPromise promise) {
            if (!other.isOpen()) {
                bytes.release();
                promise.tryFailure(new ClosedChannelException());
                return;
            }
            try {
                other.writeInbound(bytes);
                promise.trySuccess();
            } catch (final Throwable refusedByThePeer) {
                EmbeddedProtocolTest.this.listenerFailures.record(refusedByThePeer);
                promise.tryFailure(refusedByThePeer);
            }
        }

        /**
         * Closes this end and then the other, because a transport tells a peer when one end goes.
         *
         * <p>Without this, the one event other than a packet that crosses a real connection would be
         * the one event that does not cross here, and a test that closes one end and waits for the
         * other to notice would pass at the two tiers Netty connects and hang at this one. The peer's
         * own relay answers by closing this end again, which is already closed and therefore the end
         * of it.
         *
         * @param ctx     this stage's own position in the pipeline, never handed outside this class
         * @param promise the promise the close is reported through
         */
        @Override
        public void close(final @NotNull ChannelHandlerContext ctx, final @NotNull ChannelPromise promise) {
            ctx.close(promise);
            final EmbeddedChannel other = this.peer;
            if (other != null && other.isOpen()) {
                other.close();
            }
        }
    }

    /**
     * A frame waiting for the peer to finish the read it is in, with the promise of its write.
     *
     * @param bytes   the frame, owned by the relay until it is delivered or released
     * @param promise the promise of the write that carried it
     */
    private record Pending(@NotNull ByteBuf bytes, @NotNull ChannelPromise promise) {
    }
}
