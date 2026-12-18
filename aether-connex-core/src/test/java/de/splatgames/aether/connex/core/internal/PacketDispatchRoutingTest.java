package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.AbstractEventExecutor;
import io.netty.util.concurrent.DefaultEventExecutorGroup;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.EventExecutorGroup;
import io.netty.util.concurrent.UnorderedThreadPoolEventExecutor;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PacketDispatchRoutingTest {

    private static final PhaseId LOGIN = PhaseId.of("login");

    private static final PhaseId PLAY = PhaseId.of("play");

    private static final PhaseId DONE = PhaseId.of("done");

    private static final int PING_ID = 0x01;

    private static final int OFFLOAD_THREADS = 4;

    private static final int CONNECTIONS = 64;

    private static final int PACKETS_PER_CONNECTION = 128;

    private static final int PRODUCERS = 4;

    private static final int WAIT_SECONDS = 120;

    @Test
    void aPacketOfAnOffloadedPhaseIsHandledOnTheThreadItsConnectionKeepsRatherThanTheOneThatReadIt()
            throws Exception {
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(OFFLOAD_THREADS);
        try {
            final Recorder recorder = new Recorder(1);
            final Fixture fixture = fixtureFor(recorder, pool.forConnection());
            fixture.dispatcher().enterPhase(PLAY);
            try {
                fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 0));

                assertThat(recorder.handled.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
                assertThat(recorder.threadThatHandled)
                        .as("a phase that declared itself offloaded and was handled on the thread "
                                + "that read the frame has been offloaded in name only")
                        .isNotEqualTo(Thread.currentThread().getName())
                        .startsWith("connex-offload");
            } finally {
                fixture.channel().finishAndReleaseAll();
            }
        } finally {
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aPacketOfAnInlinePhaseIsHandledOnTheReadingThreadBeforeTheReadThatCarriedItReturns()
            throws Exception {
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(OFFLOAD_THREADS);
        try {
            // The same dispatcher the offloaded test uses, holding a real executor it could hand
            // this packet to: what is asserted below is that the routing chose not to, rather than
            // that there was nothing to choose. "It ran on the event loop" is trivially true of a
            // dispatcher with no executor at all, and asserting a thread name alone would also pass
            // for an offload thread that happened to be this one.
            final Recorder recorder = new Recorder(1);
            final Fixture fixture = fixtureFor(recorder, pool.forConnection());
            try {
                fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 0));

                assertThat(recorder.handledCount)
                        .as("an inline phase is handled before the read that carried its packet "
                                + "returns, which is a claim a handover cannot make however fast the "
                                + "thread it hands to happens to be")
                        .isOne();
                assertThat(recorder.threadThatHandled)
                        .as("and it is handled on the thread that read the frame")
                        .isEqualTo(Thread.currentThread().getName());
            } finally {
                fixture.channel().finishAndReleaseAll();
            }
        } finally {
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aDispatcherBuiltWithNoExecutorHandlesAnOffloadedPhaseInlineLikeEveryOtherOne() {
        final Recorder recorder = new Recorder(1);
        final Fixture fixture = fixtureFor(recorder, null);
        fixture.dispatcher().enterPhase(PLAY);
        try {
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 0));

            assertThat(fixture.dispatcher().dispatchMode())
                    .as("the phase still declares what it declared; nothing about this construction "
                            + "changes the declaration")
                    .isEqualTo(DispatchMode.ORDERED_OFFLOAD);
            assertThat(recorder.handledCount)
                    .as("a dispatcher with nowhere to hand a packet to hands it over inline rather "
                            + "than refusing it, and does so before the read returns")
                    .isOne();
            assertThat(recorder.threadThatHandled).isEqualTo(Thread.currentThread().getName());
        } finally {
            fixture.channel().finishAndReleaseAll();
        }
    }

    @Test
    void everyConnectionIsHandedItsPacketsInArrivalOrderWhileSixtyFourAreInFlight() throws Exception {
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(OFFLOAD_THREADS);
        try {
            final ArrivalOrder[] observed = dispatchEverything(connection -> pool.forConnection(), null);

            assertThat(connectionsOutOfOrder(observed))
                    .as("a connection whose packets are handled out of the order they arrived in is "
                            + "a broken conversation rather than a slow one")
                    .isEmpty();
        } finally {
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @SuppressWarnings("deprecation")
    @Test
    void theSameRunFindsAConnectionOutOfOrderOnARealUnorderedPoolSharedByEveryConnection() throws Exception {
        // Netty's own unordered executor, deprecated by Netty and named by OrderedOffloadDispatcher's
        // documentation as the thing a phase declared ORDERED_OFFLOAD must never be handed. It is
        // used here for exactly that: a real pool, four real threads, the identical submission
        // pattern, so that the assertion above is one this harness can actually fail. Whether four
        // threads overtake one another by themselves is up to the scheduler, and on two busy cores
        // they sometimes do not, so one listener holds the first packet of its connection until a
        // later one has overtaken it. Only an executor that keeps no order can let that happen.
        final UnorderedThreadPoolEventExecutor unordered =
                new UnorderedThreadPoolEventExecutor(OFFLOAD_THREADS);
        try {
            final ArrivalOrder[] observed = dispatchEverything(connection -> unordered, new CountDownLatch(1));

            assertThat(connectionsOutOfOrder(observed))
                    .as("an ordering assertion no executor in this harness can fail would still pass "
                            + "with the per-connection pinning deleted")
                    .isNotEmpty();
        } finally {
            unordered.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void anExecutorThatRefusesTheHandoverEndsTheConnectionAndReportsTheRefusalAsItself() throws Exception {
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
        final EventExecutor executor = pool.forConnection();
        assertThat(pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the pool has to have terminated before a handover to it can be refused")
                .isTrue();

        final Recorder recorder = new Recorder(1);
        final Fixture fixture = fixtureFor(recorder, executor);
        fixture.dispatcher().enterPhase(PLAY);
        try {
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 0));

            assertThat(recorder.handledCount)
                    .as("a packet that never reached the thread it was to be handled on must not "
                            + "have been handled anywhere else instead")
                    .isZero();
            assertThat(fixture.channel().isOpen())
                    .as("a connection whose packets cannot reach the thread that was to handle them "
                            + "is over, and reading on would decode packets nobody will answer")
                    .isFalse();
            assertThat(fixture.dispatcher().refused()).isTrue();
            assertThatThrownBy(() -> fixture.channel().checkException())
                    .as("the refusal is fired into the pipeline as itself, so a handler reading it "
                            + "learns which pool refused rather than finding it wrapped in "
                            + "something of this framework's")
                    .isInstanceOf(RejectedExecutionException.class)
                    .hasMessageContaining("terminated");
        } finally {
            fixture.channel().finishAndReleaseAll();
        }
    }

    @Test
    void aPeerThatOutrunsAListenerPastTheQueuesMaximumIsRefusedRatherThanQueuedWithoutLimit()
            throws Exception {
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
        final CountDownLatch releaseTheListener = new CountDownLatch(1);
        final Blocking blocking = new Blocking(releaseTheListener);
        final Fixture fixture = fixtureFor(blocking, pool.forConnection());
        fixture.dispatcher().enterPhase(PLAY);
        // One frame, retained per dispatch: what is being filled is the executor's queue, and a
        // buffer per packet would measure this machine's allocator instead.
        final ByteBuf frame = frame(PING_ID, 0);
        try {
            frame.retain();
            fixture.dispatcher().channelRead(fixture.context(), frame);
            assertThat(blocking.reached.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the one thread has to be occupied before anything can pile up behind it")
                    .isTrue();
            final int handedOver = feedUntilRefused(fixture, frame);

            assertThat(handedOver)
                    .as("the maximum is exact and this is where it falls: one packet with the "
                            + "listener, the rest of the allowance queued behind it, and the next "
                            + "one refused. A ceiling on its own would be met by a bound of one, "
                            + "and a bound of one is not what this connection was promised")
                    .isEqualTo(OrderedOffloadDispatcher.MAX_PENDING_PACKETS_PER_CONNECTION);
            assertThat(fixture.dispatcher().refused())
                    .as("past the maximum the packet is refused rather than dropped without a word")
                    .isTrue();
            assertThat(fixture.channel().isOpen()).isFalse();
            final Throwable reported = catchThrowable(() -> fixture.channel().checkException());
            assertThat(reported)
                    .as("a peer outrunning a listener is the peer's doing and a normal operating "
                            + "condition, so it arrives in the family a caller can catch by type "
                            + "rather than as an executor's own refusal out of a package this "
                            + "framework does not publish")
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC4013")
                    .hasMessageContaining("refused rather than queued");
            assertThat(((ProtocolViolationException) reported).code())
                    .isEqualTo(Diagnostics.OFFLOAD_BACKLOG_TOO_LONG);
        } finally {
            releaseTheListener.countDown();
            frame.release();
            fixture.channel().finishAndReleaseAll();
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aConnectionWithSeveralPacketsOutReportsOneFailureRatherThanOnePerPacket() throws Exception {
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
        final EventExecutor executor = pool.forConnection();
        final Throwing throwing = new Throwing(2);
        final Fixture fixture = fixtureFor(throwing, executor);
        final CountingExceptions counter = new CountingExceptions();
        fixture.channel().pipeline().addLast("counts-exceptions", counter);
        fixture.dispatcher().enterPhase(PLAY);
        try {
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 0));
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 1));
            assertThat(throwing.handled.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("both packets have to have been handled before the failures they raised can "
                            + "be counted")
                    .isTrue();
            quiesce(executor);
            fixture.channel().runPendingTasks();

            assertThat(counter.count)
                    .as("a connection is ended once; a second failure arriving behind the first is "
                            + "about a connection that is already closing, and a handler that "
                            + "answered one exception must not be handed it again per packet")
                    .isOne();
            assertThat(fixture.channel().isOpen()).isFalse();
        } finally {
            fixture.channel().finishAndReleaseAll();
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aListenerThatThrowsAfterTheDispatcherLeftThePipelineTellsTheChannelWithoutClosingIt()
            throws Exception {
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
        final EventExecutor executor = pool.forConnection();
        final CountDownLatch releaseTheListener = new CountDownLatch(1);
        final Blocking blocking = new Blocking(releaseTheListener);
        blocking.throwWhenReleased = true;
        final Fixture fixture = fixtureFor(blocking, executor);
        final CountingExceptions counter = new CountingExceptions();
        fixture.channel().pipeline().addLast("counts-exceptions", counter);
        fixture.dispatcher().enterPhase(PLAY);
        try {
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 0));
            assertThat(blocking.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            fixture.channel().pipeline().remove(fixture.dispatcher());
            releaseTheListener.countDown();
            quiesce(executor);
            fixture.channel().runPendingTasks();

            assertThat(fixture.channel().isOpen())
                    .as("the channel was handed back to the application before this packet was "
                            + "handled, and a framework that has stepped out of a pipeline does not "
                            + "reach back into it to close the channel")
                    .isTrue();
            assertThat(counter.count)
                    .as("the application still hears that its own listener threw")
                    .isOne();
        } finally {
            releaseTheListener.countDown();
            fixture.channel().finishAndReleaseAll();
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aConnectionSharingItsThreadWithOneThatOutranItsListenerIsNotEndedByThoseArrears()
            throws Exception {
        // One thread, so both connections are pinned to it and share whatever queue stands in front
        // of it. That is the arrangement a bound held by the thread rather than by the connection
        // gets wrong, and it is the arrangement a peer reaches by opening two connections.
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
        final EventExecutor shared = pool.forConnection();
        final CountDownLatch releaseTheListener = new CountDownLatch(1);
        final Blocking outrunning = new Blocking(releaseTheListener);
        final Fixture theOneThatOutrunsIt = fixtureFor(outrunning, shared);
        final Recorder theOneBeside = new Recorder(1);
        final Fixture coTenant = fixtureFor(theOneBeside, shared);
        theOneThatOutrunsIt.dispatcher().enterPhase(PLAY);
        coTenant.dispatcher().enterPhase(PLAY);
        final ByteBuf frame = frame(PING_ID, 0);
        try {
            frame.retain();
            theOneThatOutrunsIt.dispatcher().channelRead(theOneThatOutrunsIt.context(), frame);
            assertThat(outrunning.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            feedUntilRefused(theOneThatOutrunsIt, frame);
            assertThat(theOneThatOutrunsIt.dispatcher().refused())
                    .as("the connection whose peer outran its listener is the one that is ended")
                    .isTrue();
            // Read here rather than at the end, because an EmbeddedChannel hands its recorded
            // exception out once and every later pipeline call would rethrow it instead.
            assertThat(catchThrowable(() -> theOneThatOutrunsIt.channel().checkException()))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC4013");

            frame.readerIndex(0);
            frame.retain();
            coTenant.dispatcher().channelRead(coTenant.context(), frame);

            assertThat(coTenant.dispatcher().refused())
                    .as("a peer that fills one connection's allowance must not be able to end other "
                            + "people's connections; every offloaded connection on this thread "
                            + "would die on its next packet if the bound were the thread's")
                    .isFalse();
            assertThat(coTenant.channel().isOpen()).isTrue();
            releaseTheListener.countDown();
            quiesce(shared);
            assertThat(theOneBeside.handled.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("and its packet is handled once the thread it shares gets to it, rather "
                            + "than having been thrown away with the other connection")
                    .isTrue();
        } finally {
            releaseTheListener.countDown();
            frame.release();
            theOneThatOutrunsIt.channel().finishAndReleaseAll();
            coTenant.channel().finishAndReleaseAll();
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aConnectionMovedOutOfAnOffloadedPhaseHandlesTheInlinePacketBeforeTheQueuedOnes()
            throws Exception {
        // Pinned rather than fixed, because it is a shape a caller can meet rather than a defect
        // this row is closing: ordering is per connection within one dispatch mode, and a mode
        // change made by an application's own thread is where arrival order and handling order
        // part. Draining the queue at the boundary would put back the wait the mode exists to
        // avoid.
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
        final CountDownLatch releaseTheListener = new CountDownLatch(1);
        final Sequence sequence = new Sequence(releaseTheListener);
        final EventExecutor executor = pool.forConnection();
        final Fixture fixture = fixtureFor(sequence, executor);
        fixture.dispatcher().enterPhase(PLAY);
        try {
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 0));
            assertThat(sequence.reachedTheFirst.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 1));

            // An application's own thread, which is what this test thread stands in for: the one
            // caller that can still change a connection's phase while offloaded packets are out.
            fixture.dispatcher().enterPhase(DONE);
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 2));

            assertThat(sequence.handled())
                    .as("the packet of the inline phase is handled on the reading thread while the "
                            + "two before it are still queued on the offload thread")
                    .containsExactly(2);
            releaseTheListener.countDown();
            quiesce(executor);
            assertThat(sequence.awaitThree()).isTrue();
            assertThat(sequence.handled())
                    .as("arrival was [0, 1, 2] and handling is [2, 0, 1]; a caller that needs the "
                            + "two to agree keeps the connection in one dispatch mode for as long "
                            + "as it has packets out")
                    .containsExactly(2, 0, 1);
        } finally {
            releaseTheListener.countDown();
            fixture.channel().finishAndReleaseAll();
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void aListenerThatThrowsWhenItsEventLoopHasStoppedHasTheFailureRethrownRatherThanLost()
            throws Exception {
        // The one branch nothing could observe before: the loop that would have been told is gone,
        // so the close is attempted and the failure is rethrown at the executor running the task,
        // which is what makes it a record rather than a swallowed exception. The dispatcher is
        // installed with an executor of its own so that this test can stop the thing ctx.executor()
        // answers with while the offload thread is still running.
        final DefaultEventExecutorGroup theLoopThisHandlerAnswersTo = new DefaultEventExecutorGroup(1);
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
        final RecordingExecutor offload = new RecordingExecutor(pool.forConnection());
        final CountDownLatch releaseTheListener = new CountDownLatch(1);
        final Blocking blocking = new Blocking(releaseTheListener);
        blocking.throwWhenReleased = true;
        final Fixture fixture = fixtureFor(blocking, offload, theLoopThisHandlerAnswersTo);
        fixture.dispatcher().enterPhase(PLAY);
        try {
            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, 0));
            assertThat(blocking.reached.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            assertThat(theLoopThisHandlerAnswersTo.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS)
                    .await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the loop has to be gone before the failure can fail to reach it")
                    .isTrue();

            releaseTheListener.countDown();
            quiesce(offload);

            assertThat(offload.rethrown)
                    .as("a listener's exception that reaches neither a loop nor a log is an "
                            + "exception nobody ever hears about; rethrowing is what puts it in "
                            + "front of the executor that ran the task")
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("This listener refuses the packet it was handed.");
            assertThat(fixture.channel().isOpen())
                    .as("the close is still attempted, because a connection whose loop has stopped "
                            + "is over whatever this class does")
                    .isFalse();
        } finally {
            releaseTheListener.countDown();
            // No finishAndReleaseAll here: every frame this test handed over was released by the
            // dispatcher itself, and the channel's own handler sits on an executor this test has
            // stopped, so a pipeline call made now is refused by that executor rather than by
            // anything under test.
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
            theLoopThisHandlerAnswersTo.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS)
                    .await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private static int feedUntilRefused(final @NotNull Fixture fixture, final @NotNull ByteBuf frame) {
        final int ceiling = OrderedOffloadDispatcher.MAX_PENDING_PACKETS_PER_CONNECTION * 2;
        for (int handedOver = 1; handedOver <= ceiling; handedOver++) {
            frame.readerIndex(0);
            frame.retain();
            fixture.dispatcher().channelRead(fixture.context(), frame);
            if (fixture.dispatcher().refused()) {
                return handedOver;
            }
        }
        return ceiling + 1;
    }

    // EmbeddedEventLoop keeps its tasks in a plain ArrayDeque, so a task an offload thread posts to
    // it and a runPendingTasks on the test thread are a data race unless something orders them. A
    // no-op behind the work on the same serial executor is that order: it cannot run until the task
    // that posted has finished posting.
    private static void quiesce(final @NotNull EventExecutor executor) throws Exception {
        executor.submit(() -> null).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private static @NotNull ArrivalOrder[] dispatchEverything(
            final @NotNull ExecutorPerConnection executors,
            final @Nullable CountDownLatch theFirstConnectionIsOvertaken) throws Exception {
        final Fixture[] connections = new Fixture[CONNECTIONS];
        final ArrivalOrder[] observed = new ArrivalOrder[CONNECTIONS];
        final CountDownLatch handled = new CountDownLatch(CONNECTIONS * PACKETS_PER_CONNECTION);
        for (int connection = 0; connection < CONNECTIONS; connection++) {
            observed[connection] = new ArrivalOrder(PACKETS_PER_CONNECTION, handled,
                    connection == 0 ? theFirstConnectionIsOvertaken : null);
            connections[connection] = fixtureFor(observed[connection], executors.forConnection(connection));
            connections[connection].dispatcher().enterPhase(PLAY);
        }
        try {
            final Thread[] producers = new Thread[PRODUCERS];
            for (int producer = 0; producer < PRODUCERS; producer++) {
                final int mine = producer;
                // One producer owns a connection outright, as one event loop owns the connections it
                // reads: the order a connection's packets arrived in is only defined because no
                // second thread reads for it. A connection's packets are handed over in one
                // consecutive run rather than sweeping every connection once per sequence number,
                // which is what puts a connection's consecutive packets in flight at the same time
                // and so gives an unordered executor the chance to actually interleave them.
                producers[producer] = new Thread(() -> {
                    for (int connection = mine; connection < CONNECTIONS; connection += PRODUCERS) {
                        final Fixture fixture = connections[connection];
                        for (int sequence = 0; sequence < PACKETS_PER_CONNECTION; sequence++) {
                            fixture.dispatcher().channelRead(fixture.context(), frame(PING_ID, sequence));
                        }
                    }
                }, "reading-for-" + producer);
                producers[producer].start();
            }
            for (final Thread producer : producers) {
                producer.join();
            }
            assertThat(handled.await(WAIT_SECONDS, TimeUnit.SECONDS))
                    .as("the order the packets were handled in cannot be read before all of them "
                            + "have been handled")
                    .isTrue();
        } finally {
            for (final Fixture fixture : connections) {
                fixture.channel().finishAndReleaseAll();
            }
        }
        return observed;
    }

    private static @NotNull List<Integer> connectionsOutOfOrder(final @NotNull ArrivalOrder[] observed) {
        final List<Integer> outOfOrder = new ArrayList<>();
        for (int connection = 0; connection < observed.length; connection++) {
            if (!observed[connection].isInTheOrderItArrived()) {
                outOfOrder.add(connection);
            }
        }
        return outOfOrder;
    }

    // The dispatcher installed against an executor of its own, so that what ctx.executor() answers
    // with is something a test can stop while the offload thread is still running. A real
    // connection's context answers with its event loop, which cannot be stopped from under one
    // channel alone.
    private static @NotNull Fixture fixtureFor(final @NotNull PingListener listener,
                                               final @Nullable EventExecutor offload,
                                               final @NotNull EventExecutorGroup handlerExecutor) {
        final PacketDispatcher dispatcher = dispatcherFor(listener, offload);
        final EmbeddedChannel channel = new EmbeddedChannel();
        channel.pipeline().addLast(handlerExecutor, "dispatcher", dispatcher);
        return new Fixture(channel, dispatcher, channel.pipeline().context(dispatcher));
    }

    private static @NotNull Fixture fixtureFor(final @NotNull PingListener listener,
                                               final @Nullable EventExecutor offload) {
        final PacketDispatcher dispatcher = dispatcherFor(listener, offload);
        final EmbeddedChannel channel = new EmbeddedChannel(dispatcher);
        return new Fixture(channel, dispatcher, channel.pipeline().context(dispatcher));
    }

    private static @NotNull PacketDispatcher dispatcherFor(final @NotNull PingListener listener,
                                                           final @Nullable EventExecutor offload) {
        final Protocol protocol = protocol();
        final ProtocolTable table = ProtocolTables.of(protocol);
        final PacketListener[] listeners = new PacketListener[table.phaseCount()];
        listeners[table.phaseIndex(LOGIN)] = listener;
        listeners[table.phaseIndex(PLAY)] = listener;
        listeners[table.phaseIndex(DONE)] = listener;
        return new PacketDispatcher(
                table, protocol, PacketDirection.TO_ACCEPTOR, listeners, LOGIN, offload);
    }

    private static @NotNull Protocol protocol() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(PLAY, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
                .declarePhase(DONE)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, PLAY)
                .declareTransition(PLAY, DONE)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, new PingCodec())
                .register(PLAY, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, new PingCodec())
                .register(DONE, PacketDirection.TO_ACCEPTOR, PING_ID,
                        Ping.class, PingListener.class, new PingCodec())
                .build();
    }

    // Direct rather than heap: a frame handed to this handler is released by it, and Netty's leak
    // detector never sees an unpooled heap buffer at any detection level.
    private static @NotNull ByteBuf frame(final int packetId, final int sequence) {
        final ByteBuf frame = Unpooled.directBuffer();
        final PacketBuffer written = PacketBuffer.wrapping(frame);
        written.writeVarInt(packetId);
        written.writeVarInt(sequence);
        return frame;
    }

    @FunctionalInterface
    private interface ExecutorPerConnection {

        @NotNull EventExecutor forConnection(int connection);
    }

    private record Fixture(EmbeddedChannel channel, PacketDispatcher dispatcher, ChannelHandlerContext context) {
    }

    private static final class Recorder implements PingListener {

        private final CountDownLatch handled;

        private volatile String threadThatHandled;

        private volatile int handledCount;

        private Recorder(final int expected) {
            this.handled = new CountDownLatch(expected);
        }

        @Override
        public void onPing(final Ping packet) {
            this.threadThatHandled = Thread.currentThread().getName();
            this.handledCount++;
            this.handled.countDown();
        }
    }

    private static final class Blocking implements PingListener {

        private final CountDownLatch reached = new CountDownLatch(1);

        private final CountDownLatch release;

        private volatile boolean throwWhenReleased;

        private Blocking(final @NotNull CountDownLatch release) {
            this.release = release;
        }

        @Override
        public void onPing(final Ping packet) {
            this.reached.countDown();
            try {
                if (!this.release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The blocking listener was never released.");
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("The blocking listener was interrupted.", interrupted);
            }
            if (this.throwWhenReleased) {
                throw new IllegalStateException("This listener refuses the packet it was handed.");
            }
        }
    }

    private static final class Throwing implements PingListener {

        private final CountDownLatch handled;

        private Throwing(final int expected) {
            this.handled = new CountDownLatch(expected);
        }

        @Override
        public void onPing(final Ping packet) {
            this.handled.countDown();
            throw new IllegalStateException("This listener refuses packet " + packet.sequence() + ".");
        }
    }

    // Records the order packets were handled in across both threads, and holds the first one until
    // the test lets it go.
    private static final class Sequence implements PingListener {

        private final List<Integer> order = Collections.synchronizedList(new ArrayList<>());

        private final CountDownLatch reachedTheFirst = new CountDownLatch(1);

        private final CountDownLatch three = new CountDownLatch(3);

        private final CountDownLatch release;

        private Sequence(final @NotNull CountDownLatch release) {
            this.release = release;
        }

        @Override
        public void onPing(final Ping packet) {
            if (packet.sequence() == 0) {
                this.reachedTheFirst.countDown();
                try {
                    if (!this.release.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("The first packet was never released.");
                    }
                } catch (final InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("The first packet was interrupted.", interrupted);
                }
            }
            this.order.add(packet.sequence());
            this.three.countDown();
        }

        private @NotNull List<Integer> handled() {
            synchronized (this.order) {
                return List.copyOf(this.order);
            }
        }

        private boolean awaitThree() throws InterruptedException {
            return this.three.await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    // A real executor with one thing added: what a task threw out of run(), which is what Netty's
    // own executor would otherwise only write to a log this test cannot read.
    private static final class RecordingExecutor extends AbstractEventExecutor {

        private final EventExecutor delegate;

        private volatile Throwable rethrown;

        private RecordingExecutor(final @NotNull EventExecutor delegate) {
            this.delegate = delegate;
        }

        @Override
        public void execute(final @NotNull Runnable command) {
            this.delegate.execute(() -> {
                try {
                    command.run();
                } catch (final Throwable thrown) {
                    this.rethrown = thrown;
                }
            });
        }

        @Override
        public boolean inEventLoop(final Thread thread) {
            return this.delegate.inEventLoop(thread);
        }

        @Override
        public boolean isShuttingDown() {
            return this.delegate.isShuttingDown();
        }

        @Override
        public io.netty.util.concurrent.Future<?> shutdownGracefully(final long quietPeriod,
                                                                     final long timeout,
                                                                     final TimeUnit unit) {
            return this.delegate.shutdownGracefully(quietPeriod, timeout, unit);
        }

        @Override
        public io.netty.util.concurrent.Future<?> terminationFuture() {
            return this.delegate.terminationFuture();
        }

        @Override
        @SuppressWarnings("deprecation")
        public void shutdown() {
            this.delegate.shutdown();
        }

        @Override
        public boolean isShutdown() {
            return this.delegate.isShutdown();
        }

        @Override
        public boolean isTerminated() {
            return this.delegate.isTerminated();
        }

        @Override
        public boolean awaitTermination(final long timeout, final TimeUnit unit)
                throws InterruptedException {
            return this.delegate.awaitTermination(timeout, unit);
        }
    }

    private static final class CountingExceptions extends ChannelInboundHandlerAdapter {

        private int count;

        @Override
        public void exceptionCaught(final ChannelHandlerContext ctx, final Throwable cause) {
            this.count++;
        }
    }

    private static final class ArrivalOrder implements PingListener {

        private final int[] handledInThisOrder;

        private final CountDownLatch handled;

        private int count;

        private final @Nullable CountDownLatch overtaken;

        private ArrivalOrder(final int packets, final @NotNull CountDownLatch handled,
                             final @Nullable CountDownLatch overtaken) {
            this.handledInThisOrder = new int[packets];
            this.handled = handled;
            this.overtaken = overtaken;
        }

        @Override
        public void onPing(final Ping packet) {
            if (this.overtaken != null && packet.sequence() == 0) {
                awaitBeingOvertaken(this.overtaken);
            }
            // Read into a local first: on the unordered control every thread of the pool reaches
            // this at once, and re-reading the field for the write could index one past the array.
            final int position = this.count;
            if (position < this.handledInThisOrder.length) {
                this.handledInThisOrder[position] = packet.sequence();
            }
            this.count++;
            if (this.overtaken != null && packet.sequence() != 0) {
                this.overtaken.countDown();
            }
            this.handled.countDown();
        }

        private static void awaitBeingOvertaken(final @NotNull CountDownLatch overtaken) {
            try {
                // A wait that runs out leaves the order intact, and the test then says so.
                overtaken.await(WAIT_SECONDS / 2, TimeUnit.SECONDS);
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }

        private boolean isInTheOrderItArrived() {
            if (this.count != this.handledInThisOrder.length) {
                return false;
            }
            for (int position = 0; position < this.handledInThisOrder.length; position++) {
                if (this.handledInThisOrder[position] != position) {
                    return false;
                }
            }
            return true;
        }
    }

    interface PingListener extends PacketListener {

        void onPing(Ping packet);
    }

    record Ping(int sequence) implements Packet<PingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeVarInt(this.sequence);
        }

        @Override
        public void handle(final @NotNull PingListener listener) {
            listener.onPing(this);
        }
    }

    record PingCodec() implements Codec<Ping> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Ping value) {
            value.write(buffer);
        }

        @Override
        public @NotNull Ping decode(final @NotNull PacketBuffer buffer) {
            return new Ping(buffer.readVarInt());
        }
    }
}
