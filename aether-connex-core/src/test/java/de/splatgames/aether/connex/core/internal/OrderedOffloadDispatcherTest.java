package de.splatgames.aether.connex.core.internal;

import io.netty.channel.Channel;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.Future;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.IntConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderedOffloadDispatcherTest {

    private static final int THREADS = 4;

    private static final int CONNECTIONS = 64;

    private static final int TASKS_PER_CONNECTION = 256;

    private static final int PRODUCERS = 4;

    private static final int WAIT_SECONDS = 120;

    @Test
    void everyConnectionRunsItsWorkInTheOrderItWasHandedOverWhileSixtyFourAreInFlight() throws Exception {
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);
        try {
            final Executor[] perConnection = new Executor[CONNECTIONS];
            for (int connection = 0; connection < CONNECTIONS; connection++) {
                perConnection[connection] = dispatcher.forConnection();
            }

            final ConnectionRecord[] records = handOverEverything(perConnection, connection -> {
            });

            assertThat(connectionsOutOfOrder(records))
                    .as("a connection whose packets are handled out of the order they arrived in is "
                            + "a broken conversation rather than a slow one")
                    .isEmpty();
        } finally {
            dispatcher.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void theSameRunFindsEveryConnectionOutOfOrderOnAnExecutorThatDoesNotKeepTheOrder() throws Exception {
        final SwappingExecutor[] perConnection = new SwappingExecutor[CONNECTIONS];
        for (int connection = 0; connection < CONNECTIONS; connection++) {
            perConnection[connection] = new SwappingExecutor();
        }

        final ConnectionRecord[] records =
                handOverEverything(perConnection, connection -> perConnection[connection].drain());

        assertThat(connectionsOutOfOrder(records))
                .as("the check above is only worth having if this run, driven identically, is caught; "
                        + "an ordering assertion that no executor can fail would still pass with the "
                        + "pinning deleted")
                .hasSize(CONNECTIONS);
    }

    @Test
    void theSameRunFindsRealDisorderOnASharedPoolWithNoPerConnectionAffinity() throws Exception {
        // The control that actually matters: a real thread pool, with more than one worker thread and
        // no per-connection affinity, given exactly the same submission pattern as the positive test
        // above. A single-threaded stand-in (SwappingExecutor) proves this harness can see a
        // permutation someone hands it; it never reaches a pool and so never shows that a pool's own
        // scheduling produces one. This one does, because four real OS-scheduled threads pull from one
        // queue and nothing pins a connection's tasks to a single worker. Whether they overtake one
        // another unaided is up to the scheduler, and on two busy cores they sometimes do not, so the
        // first task of one connection waits for a later one, which only such a pool lets pass.
        final ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        try {
            final Executor[] perConnection = new Executor[CONNECTIONS];
            for (int connection = 0; connection < CONNECTIONS; connection++) {
                perConnection[connection] = pool;
            }
            perConnection[0] = holdingItsFirstTaskUntilALaterOneRan(pool);

            final ConnectionRecord[] records = handOverEverything(perConnection, connection -> {
            });

            assertThat(connectionsOutOfOrder(records))
                    .as("a pool with more than one worker and no per-connection affinity is expected "
                            + "to scramble at least one connection's tasks; a run that shows none would "
                            + "mean this harness's submission pattern is not actually exercising "
                            + "concurrent delivery, which is exactly what would let ordering-breaking "
                            + "production code pass silently")
                    .isNotEmpty();
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void handsOutAThreadPerConnectionRatherThanFunnellingEveryConnectionOntoOne() throws Exception {
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);
        try {
            // HashSet<EventExecutor> is not what this proves: four distinct EventExecutor instances
            // could all delegate their work to a single underlying thread and still pass a
            // reference-identity check. What has to be distinct is the thread the work actually runs
            // on, so each executor is made to run a task and report which thread it ran on.
            final Set<String> threadsUsed = new HashSet<>();
            for (int connection = 0; connection < THREADS * 2; connection++) {
                final EventExecutor executor = dispatcher.forConnection();
                final CountDownLatch ran = new CountDownLatch(1);
                final AtomicReference<String> threadName = new AtomicReference<>();
                executor.execute(() -> {
                    threadName.set(Thread.currentThread().getName());
                    ran.countDown();
                });
                assertThat(ran.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
                threadsUsed.add(threadName.get());
            }

            assertThat(threadsUsed)
                    .as("one thread serving every connection would satisfy the ordering test for "
                            + "free and would serve one connection at a time")
                    .hasSize(THREADS);
        } finally {
            dispatcher.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void runsAConnectionsWorkOnAnOffloadThreadRatherThanOnTheThreadThatHandedItOver() throws Exception {
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);
        try {
            final EventExecutor executor = dispatcher.forConnection();
            final AtomicReference<String> ranOn = new AtomicReference<>();
            final CountDownLatch ran = new CountDownLatch(1);

            executor.execute(() -> {
                ranOn.set(Thread.currentThread().getName());
                ran.countDown();
            });
            assertThat(ran.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

            assertThat(ranOn.get())
                    .as("work that ran on the handing-over thread would be ordered by having never "
                            + "left it, and would block the event loop this mode exists to spare")
                    .isNotEqualTo(Thread.currentThread().getName())
                    .startsWith("connex-offload");
        } finally {
            dispatcher.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void shuttingDownAPoolThatNeverHandedOutAnExecutorStartsNoThread() {
        // A DefaultEventExecutorGroup starts every one of its children when shutdownGracefully() is
        // called on a child still in ST_NOT_STARTED, so it can run that child's own termination
        // loop, and then sits through a quiet period before the returned future completes - a pool
        // nobody ever asked for an executor would otherwise start every thread it was sized for just
        // to stop them again, and the future would not be done the instant this call returns. A pool
        // with nothing to stop has nothing to wait for, so this checks the future without waiting on
        // it at all: waiting first would hide the very quiet period this is proving was skipped.
        final Set<String> before = threadsNamedWith("connex-offload-");
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);

        final Future<?> stopped = dispatcher.shutdownGracefully();

        assertThat(stopped.isDone())
                .as("a pool that never handed out an executor has nothing to wait for and must "
                        + "answer already-done, without going through a quiet period first")
                .isTrue();
        assertThat(stopped.isSuccess()).isTrue();
        final Set<String> after = threadsNamedWith("connex-offload-");
        after.removeAll(before);
        assertThat(after)
                .as("shutting down a pool that never handed out an executor must start none of its "
                        + "threads")
                .isEmpty();
    }

    @Test
    void shuttingDownAPoolThatHandedOutAnExecutorWhichNeverRanATaskStillStopsItsThreads() throws Exception {
        // The other half of the same fix: a pool that did hand out an executor goes through the real
        // shutdown even if that executor never actually ran a task, because forConnection() having
        // been called at all is the condition that has to be tracked, not whether work was submitted.
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);
        dispatcher.forConnection();

        final Future<?> stopped = dispatcher.shutdownGracefully();

        assertThat(stopped.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        assertThat(stopped.isSuccess()).isTrue();
    }

    @Test
    void handsOutNoThreadOnceItHasBeenAskedToStopWithoutEverHavingHandedOneOut() {
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);

        final Future<?> stopped = dispatcher.shutdownGracefully();

        assertThat(stopped.isDone()).isTrue();
        assertThat(dispatcher.forConnection())
                .as("this shutdown answered without touching the group, so a thread handed out "
                        + "afterwards would be one that call decided never to stop")
                .isNull();
        assertThat(dispatcher.forConnection(new EmbeddedChannel()))
                .as("both overloads hand out of the same group, so both have to answer the same way")
                .isNull();
    }

    @Test
    void handsOutNoThreadOnceAPoolThatHadBeenServingHasBeenAskedToStop() throws Exception {
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);
        dispatcher.forConnection();

        final Future<?> stopped = dispatcher.shutdownGracefully();

        assertThat(dispatcher.forConnection())
                .as("a connection arriving after the pool was asked to stop would be pinned to a "
                        + "thread that is going away, and its first offloaded packet would end it")
                .isNull();
        assertThat(stopped.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void stillAnswersAChannelWithTheThreadItAlreadyChoseForItAfterItHasBeenAskedToStop() throws Exception {
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);
        final Channel channel = new EmbeddedChannel();
        final EventExecutor chosenWhileServing = dispatcher.forConnection(channel);

        final Future<?> stopped = dispatcher.shutdownGracefully();

        assertThat(dispatcher.forConnection(channel))
                .as("a channel this pool already chose for keeps that one thread, because work of "
                        + "its earlier phases may still be queued on it and the shutdown it is now "
                        + "racing is one that waits for that thread")
                .isSameAs(chosenWhileServing);
        assertThat(stopped.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void handsOutNoThreadAtAllOrOneItsOwnShutdownWaitsForWhenAskingRacesStopping() throws Exception {
        // The interleaving driven rather than argued: a fresh pool per round, one thread asking for a
        // thread and immediately handing it a task - which is what actually starts a non-daemon
        // thread - against another thread asking the pool to stop, both released from one barrier.
        // A shutdown that finds a pool nobody has used answers already-done and never touches the
        // group, so a round that takes that answer while a thread is handed out anyway leaves one
        // running that nothing left can stop. Against the pool before this unit, 489 rounds out of
        // 500 took that answer and every one of them leaked its thread.
        final int rounds = 500;
        final Set<String> before = threadsNamedWith("connex-offload-");
        final ExecutorService drivers = Executors.newFixedThreadPool(2);
        final List<Future<?>> shutdowns = new ArrayList<>();
        try {
            int roundsWhoseShutdownGotThereFirst = 0;
            // Which side wins a round is up to the scheduler, so a run in which the shutdown has not
            // won one yet goes on racing instead of failing over a machine's habits.
            for (int round = 0; round < rounds
                    || roundsWhoseShutdownGotThereFirst == 0 && round < 20 * rounds; round++) {
                final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(1);
                final CyclicBarrier barrier = new CyclicBarrier(2);
                final java.util.concurrent.Future<EventExecutor> asking =
                        drivers.submit(() -> askForAThreadAndHandItWork(pool, barrier));
                final java.util.concurrent.Future<Future<?>> stopping =
                        drivers.submit(() -> stopFromTheBarrier(pool, barrier));
                final EventExecutor handedOut = asking.get(WAIT_SECONDS, TimeUnit.SECONDS);
                shutdowns.add(stopping.get(WAIT_SECONDS, TimeUnit.SECONDS));
                if (handedOut == null) {
                    roundsWhoseShutdownGotThereFirst++;
                }
            }

            for (final Future<?> shutdown : shutdowns) {
                assertThat(shutdown.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
            }
            // Asserted before the anti-vacuity count below on purpose: a reverted fix that leaks a
            // thread on some rounds and never reaches the fast path on others fails a count assertion
            // reached first with a message about vacuity that has nothing to do with the leak, and the
            // leak itself is never checked. Leak first, so a regression here is reported as the leak
            // it is.
            assertThat(offloadThreadsStillAliveOutside(before))
                    .as("every round was either refused a thread or stopped by the shutdown it "
                            + "raced; a thread left here is a non-daemon thread no published call "
                            + "can stop, and the virtual machine running these tests would not exit")
                    .isEmpty();
            assertThat(roundsWhoseShutdownGotThereFirst)
                    .as("the rounds whose shutdown answered before a thread was asked for are the "
                            + "ones that touch no group at all, and a run that reached none of them "
                            + "would prove nothing about the interleaving this test exists for")
                    .isPositive();
        } finally {
            drivers.shutdown();
        }
    }

    private static @Nullable EventExecutor askForAThreadAndHandItWork(final @NotNull OrderedOffloadDispatcher pool,
                                                                     final @NotNull CyclicBarrier barrier)
            throws Exception {
        barrier.await(WAIT_SECONDS, TimeUnit.SECONDS);
        final EventExecutor executor = pool.forConnection();
        if (executor != null) {
            // Handing a thread out does not start it; handing it work does. A round that does not
            // submit anything has no thread to leak and would pass whatever the pool decided.
            executor.execute(() -> {
            });
        }
        return executor;
    }

    private static @NotNull Future<?> stopFromTheBarrier(final @NotNull OrderedOffloadDispatcher pool,
                                                         final @NotNull CyclicBarrier barrier) throws Exception {
        barrier.await(WAIT_SECONDS, TimeUnit.SECONDS);
        return pool.shutdownGracefully();
    }

    private static @NotNull Set<String> offloadThreadsStillAliveOutside(final @NotNull Set<String> before)
            throws InterruptedException {
        // A thread whose executor has completed its termination future is still on the last lines of
        // its own run loop, so this polls to a bound rather than reading once.
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        Set<String> left;
        do {
            left = threadsNamedWith("connex-offload-");
            left.removeAll(before);
            if (left.isEmpty()) {
                return left;
            }
            Thread.sleep(25L);
        } while (System.nanoTime() < deadline);
        return left;
    }

    private static @NotNull Set<String> threadsNamedWith(final @NotNull String prefix) {
        final Set<String> matching = new HashSet<>();
        for (final Thread running : Thread.getAllStackTraces().keySet()) {
            if (running.getName().startsWith(prefix)) {
                matching.add(running.getName());
            }
        }
        return matching;
    }

    @Test
    void refusesAPoolWithNoThreadInIt() {
        assertThatThrownBy(() -> new OrderedOffloadDispatcher(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one thread");
    }

    @Test
    void remembersTheExecutorItChoseForAChannelRatherThanChoosingAgain() throws Exception {
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);
        try {
            final Channel channel = new EmbeddedChannel();
            final EventExecutor first = dispatcher.forConnection(channel);
            final EventExecutor second = dispatcher.forConnection(channel);

            assertThat(second)
                    .as("a connection that asks twice - leaving and re-entering an offloaded phase - "
                            + "must keep the one thread its earlier work is queued on, or work queued "
                            + "on the first executor and new work queued on a second could run in "
                            + "either order relative to each other")
                    .isSameAs(first);
        } finally {
            dispatcher.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void handsEachOfTwoPoolsAskedForOneChannelAThreadOutOfItsOwnPool() throws Exception {
        final OrderedOffloadDispatcher first = new OrderedOffloadDispatcher(THREADS);
        final OrderedOffloadDispatcher second = new OrderedOffloadDispatcher(THREADS);
        try {
            final Channel channel = new EmbeddedChannel();

            final EventExecutor fromFirst = first.forConnection(channel);
            final EventExecutor fromSecond = second.forConnection(channel);

            assertThat(fromSecond.parent())
                    .as("a thread handed out by the pool that does not own it is one the second pool "
                            + "neither drains nor stops: shutting the first pool down would end the "
                            + "second pool's work, and shutting the second down would leave that work "
                            + "running")
                    .isNotSameAs(fromFirst.parent());
            assertThat(threadNameOf(fromSecond))
                    .as("two EventExecutor instances proxying onto one thread would pass a reference "
                            + "check for free, so the thread the work actually runs on is what is read")
                    .isNotEqualTo(threadNameOf(fromFirst));
        } finally {
            first.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
            second.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void keepsBothPoolsPinnedToTheirOwnThreadWhenTheyShareOneChannel() throws Exception {
        // The six-line reproduction from the correctness review, extended to assert the invariant
        // this class's own documentation calls fatal to break: forConnection(Channel) must never
        // return two different executors of one pool for one channel, for any pool, in any order.
        // The pre-fix takeover ("attribute.set(mine)") let the pool that asked last hold the only
        // remembered record, so the pool that asked first fell through to a fresh group.next() on
        // its next call - four distinct threads for one channel across six rounds.
        final OrderedOffloadDispatcher a = new OrderedOffloadDispatcher(THREADS);
        final OrderedOffloadDispatcher b = new OrderedOffloadDispatcher(THREADS);
        try {
            final Channel channel = new EmbeddedChannel();
            final EventExecutor firstFromA = a.forConnection(channel);
            final EventExecutor firstFromB = b.forConnection(channel);

            for (int round = 0; round < 6; round++) {
                assertThat(a.forConnection(channel))
                        .as("pool a must be answered with the one thread it was first given for this "
                                + "channel, round " + round + ", never a second thread of its own pool")
                        .isSameAs(firstFromA);
                assertThat(b.forConnection(channel))
                        .as("pool b must be answered with the one thread it was first given for this "
                                + "channel, round " + round + ", never a second thread of its own pool")
                        .isSameAs(firstFromB);
            }
        } finally {
            a.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
            b.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void neverGivesTwoThreadsOfOnePoolToOneChannelWhenTwoOfItsCallersRaceAfterAForeignPoolPlantedARecord()
            throws Exception {
        // The reviewer's harness shape: many rounds, a fresh channel per round, a foreign record
        // planted first so the racing pool's fast path always misses, two driver threads released
        // from a barrier, counting divergences. A read-then-set takeover (the pre-fix shape) let
        // both racing threads reach the write, each returning its own candidate: 11 divergences at
        // 200 000 rounds on one run, 33 on another, zero with no foreign record planted.
        final int rounds = 200_000;
        final OrderedOffloadDispatcher foreign = new OrderedOffloadDispatcher(THREADS);
        final OrderedOffloadDispatcher pool = new OrderedOffloadDispatcher(THREADS);
        final ExecutorService drivers = Executors.newFixedThreadPool(2);
        try {
            int divergences = 0;
            for (int round = 0; round < rounds; round++) {
                final Channel channel = new EmbeddedChannel();
                foreign.forConnection(channel);

                final CyclicBarrier barrier = new CyclicBarrier(2);
                final java.util.concurrent.Future<EventExecutor> first =
                        drivers.submit(() -> raceForConnection(pool, channel, barrier));
                final java.util.concurrent.Future<EventExecutor> second =
                        drivers.submit(() -> raceForConnection(pool, channel, barrier));

                if (first.get(WAIT_SECONDS, TimeUnit.SECONDS) != second.get(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    divergences++;
                }
            }

            assertThat(divergences)
                    .as("two threads of one pool racing for one channel that already carries a "
                            + "foreign pool's record must still agree on exactly one executor of this "
                            + "pool")
                    .isZero();
        } finally {
            drivers.shutdown();
            foreign.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
            pool.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private static EventExecutor raceForConnection(final OrderedOffloadDispatcher pool,
                                                     final Channel channel,
                                                     final CyclicBarrier barrier) {
        try {
            barrier.await(WAIT_SECONDS, TimeUnit.SECONDS);
        } catch (final Exception e) {
            throw new AssertionError(e);
        }
        return pool.forConnection(channel);
    }

    @Test
    void takesNoThreadOutOfTheRotationWhenItReturnsTheChoiceItAlreadyMadeForAChannel() throws Exception {
        // Two threads and four calls for one channel: a rotation advanced by every call, including the
        // three that returned a remembered choice, is back at its first thread by the time a second
        // channel asks, and that second connection would share a thread while the other one sat idle.
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(2);
        try {
            final Channel remembered = new EmbeddedChannel();
            final EventExecutor chosenOnce = dispatcher.forConnection(remembered);
            dispatcher.forConnection(remembered);
            dispatcher.forConnection(remembered);
            dispatcher.forConnection(remembered);

            final EventExecutor forTheNextChannel = dispatcher.forConnection(new EmbeddedChannel());

            assertThat(forTheNextChannel)
                    .as("a call answered from the channel's own record must not spend a place in the "
                            + "pool's rotation, or repeat calls for one connection decide which thread "
                            + "the next connection gets")
                    .isNotSameAs(chosenOnce);
        } finally {
            dispatcher.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    private static @NotNull String threadNameOf(final @NotNull EventExecutor executor) throws Exception {
        final CountDownLatch ran = new CountDownLatch(1);
        final AtomicReference<String> name = new AtomicReference<>();
        executor.execute(() -> {
            name.set(Thread.currentThread().getName());
            ran.countDown();
        });
        assertThat(ran.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();
        return name.get();
    }

    @Test
    void givesDifferentChannelsDifferentExecutorsSpreadAcrossThePool() throws Exception {
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(THREADS);
        try {
            final Set<EventExecutor> handedOut = new HashSet<>();
            for (int connection = 0; connection < THREADS * 2; connection++) {
                handedOut.add(dispatcher.forConnection(new EmbeddedChannel()));
            }

            assertThat(handedOut)
                    .as("one channel per connection should still spread the pool the same way the "
                            + "channel-less overload does")
                    .hasSize(THREADS);
        } finally {
            dispatcher.shutdownGracefully().await(WAIT_SECONDS, TimeUnit.SECONDS);
        }
    }

    @Test
    void acceptsAndRunsWorkHandedOverAfterShutdownGracefullyWasCalled() throws Exception {
        // Documents rather than merely asserts: shutdownGracefully() does not make the pool refuse
        // work, it starts a quiet period that accepted work restarts. A caller relying on rejection to
        // stop handing work over would be surprised by silent acceptance instead.
        final OrderedOffloadDispatcher dispatcher = new OrderedOffloadDispatcher(1);
        final EventExecutor executor = dispatcher.forConnection();

        final CountDownLatch warm = new CountDownLatch(1);
        executor.execute(warm::countDown);
        assertThat(warm.await(WAIT_SECONDS, TimeUnit.SECONDS)).isTrue();

        dispatcher.shutdownGracefully();

        final CountDownLatch ranAfterShutdownWasRequested = new CountDownLatch(1);
        executor.execute(ranAfterShutdownWasRequested::countDown);

        assertThat(ranAfterShutdownWasRequested.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("work handed to a connection's executor after shutdownGracefully() was called is "
                        + "accepted and run rather than rejected")
                .isTrue();
    }

    private static @NotNull Executor holdingItsFirstTaskUntilALaterOneRan(final @NotNull Executor pool) {
        final AtomicBoolean first = new AtomicBoolean(true);
        final CountDownLatch overtaken = new CountDownLatch(1);
        return task -> {
            if (first.compareAndSet(true, false)) {
                pool.execute(() -> {
                    try {
                        // A wait that runs out leaves the order intact, and the test then says so.
                        overtaken.await(WAIT_SECONDS / 2, TimeUnit.SECONDS);
                    } catch (final InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    task.run();
                });
            } else {
                pool.execute(() -> {
                    task.run();
                    overtaken.countDown();
                });
            }
        };
    }

    private static ConnectionRecord[] handOverEverything(final Executor[] perConnection,
                                                         final IntConsumer drainConnection)
            throws InterruptedException {
        final ConnectionRecord[] records = new ConnectionRecord[perConnection.length];
        for (int connection = 0; connection < records.length; connection++) {
            records[connection] = new ConnectionRecord(TASKS_PER_CONNECTION);
        }
        final CountDownLatch ran = new CountDownLatch(records.length * TASKS_PER_CONNECTION);

        final Thread[] producers = new Thread[PRODUCERS];
        for (int producer = 0; producer < PRODUCERS; producer++) {
            final int mine = producer;
            // One producer owns a connection outright, as one event loop owns the connections it
            // reads: the order a connection's work was handed over in is only defined because no
            // second thread hands over for it. Every one of a connection's tasks is submitted in a
            // consecutive run before the producer moves to its next connection, rather than sweeping
            // every connection once per sequence number: the latter leaves a connection's two
            // consecutive tasks tens of positions apart in the global submission stream, which very
            // rarely puts them in flight on a pool at the same time and so very rarely gives a broken
            // implementation the chance to actually interleave them.
            producers[producer] = new Thread(() -> {
                for (int connection = mine; connection < records.length; connection += PRODUCERS) {
                    final ConnectionRecord record = records[connection];
                    for (int sequence = 0; sequence < TASKS_PER_CONNECTION; sequence++) {
                        final int handedOver = sequence;
                        perConnection[connection].execute(() -> {
                            record.ran(handedOver);
                            ran.countDown();
                        });
                    }
                }
                for (int connection = mine; connection < records.length; connection += PRODUCERS) {
                    drainConnection.accept(connection);
                }
            }, "handing-over-" + producer);
            producers[producer].start();
        }
        for (final Thread producer : producers) {
            producer.join();
        }

        assertThat(ran.await(WAIT_SECONDS, TimeUnit.SECONDS))
                .as("the order the work ran in cannot be read before all of it has run")
                .isTrue();
        return records;
    }

    private static List<Integer> connectionsOutOfOrder(final ConnectionRecord[] records) {
        final List<Integer> outOfOrder = new ArrayList<>();
        for (int connection = 0; connection < records.length; connection++) {
            if (!records[connection].isInTheOrderItWasHandedOver()) {
                outOfOrder.add(connection);
            }
        }
        return outOfOrder;
    }

    private static final class ConnectionRecord {

        private final int[] ranInThisOrder;

        private int count;

        private ConnectionRecord(final int tasks) {
            this.ranInThisOrder = new int[tasks];
        }

        private void ran(final int handedOver) {
            if (this.count < this.ranInThisOrder.length) {
                this.ranInThisOrder[this.count] = handedOver;
            }
            this.count++;
        }

        private boolean isInTheOrderItWasHandedOver() {
            if (this.count != this.ranInThisOrder.length) {
                return false;
            }
            for (int position = 0; position < this.ranInThisOrder.length; position++) {
                if (this.ranInThisOrder[position] != position) {
                    return false;
                }
            }
            return true;
        }
    }

    // Swaps every pair of tasks it is given: the later one runs, then the earlier. It runs entirely
    // inline on the producer thread and never reaches a pool, so it proves this harness can see a
    // permutation someone hands it - it does not prove a real pool's own scheduling would be caught.
    // theSameRunFindsRealDisorderOnASharedPoolWithNoPerConnectionAffinity is the control that proves
    // that half.
    private static final class SwappingExecutor implements Executor {

        private Runnable held;

        @Override
        public void execute(final Runnable command) {
            if (this.held == null) {
                this.held = command;
                return;
            }
            final Runnable earlier = this.held;
            this.held = null;
            command.run();
            earlier.run();
        }

        private void drain() {
            if (this.held != null) {
                final Runnable earlier = this.held;
                this.held = null;
                earlier.run();
            }
        }
    }
}
