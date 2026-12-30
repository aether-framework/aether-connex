package de.splatgames.aether.connex.core.internal;

import io.netty.util.concurrent.DefaultEventExecutor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What a connection has in the queue of its offload thread: one entry, its turn, however many of its
 * packets wait, and after its end an entry that holds nothing of it.
 *
 * <p>The thread is kept inside a task of the test, so that everything handed over waits behind it,
 * and the queue of the thread is counted while it waits. Nothing here waits for a duration.
 */
@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BacklogTurnTest {

    private static final int WAIT_SECONDS = 30;

    private static final int PACKETS = 100;

    private final DefaultEventExecutor thread = new DefaultEventExecutor();

    private final CountDownLatch threadMayGoOn = new CountDownLatch(1);

    private final List<String> ran = new CopyOnWriteArrayList<>();

    private final List<String> skipped = new CopyOnWriteArrayList<>();

    @AfterEach
    void stopTheThread() throws Exception {
        this.threadMayGoOn.countDown();
        this.thread.shutdownGracefully(0, WAIT_SECONDS, TimeUnit.SECONDS).await(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    @Test
    void manyWaitingPacketsOfOneConnectionAreOneEntryInTheQueueOfTheThread() throws Exception {
        keepTheThreadBusy();
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();

        handOver(backlog, PACKETS, false);

        assertThat(this.thread.pendingTasks()).as("entries in the queue of the thread").isEqualTo(1);
        letTheThreadGoOn();
        assertThat(this.ran).as("handled in the order they were handed over").hasSize(PACKETS)
                .startsWith("p0", "p1", "p2").endsWith("p99");
        assertThat(this.skipped).isEmpty();
    }

    @Test
    void theEndOfAConnectionTakesItsWaitingPacketsOutOfTheLineAtOnce() throws Exception {
        keepTheThreadBusy();
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        handOver(backlog, PACKETS, false);

        backlog.end();

        assertThat(this.skipped).as("given back by the end, before the thread came free").hasSize(PACKETS)
                .startsWith("p0", "p1", "p2").endsWith("p99");
        assertThat(this.thread.pendingTasks()).as("the empty entry the end left behind").isEqualTo(1);
        letTheThreadGoOn();
        assertThat(this.ran).as("no packet of an ended connection is handled").isEmpty();
    }

    @Test
    void aPacketHandedOverAfterTheEndNeverWaits() throws Exception {
        keepTheThreadBusy();
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        backlog.end();

        handOver(backlog, 1, false);

        assertThat(this.skipped).containsExactly("p0");
        assertThat(this.thread.pendingTasks()).as("entries in the queue of the thread").isZero();
        letTheThreadGoOn();
        assertThat(this.ran).isEmpty();
    }

    @Test
    void packetsKeptForAfterTheEndKeepTheirTurnAndAreHandledInOrder() throws Exception {
        keepTheThreadBusy();
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        handOver(backlog, 3, true);

        backlog.end();

        assertThat(this.skipped).isEmpty();
        assertThat(this.thread.pendingTasks()).as("entries in the queue of the thread").isEqualTo(1);
        letTheThreadGoOn();
        assertThat(this.ran).containsExactly("p0", "p1", "p2");
    }

    @Test
    void aStepThatIsNoPacketIsDroppedAtTheEndAndNeverRun() throws Exception {
        keepTheThreadBusy();
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        handOver(backlog, 2, false);
        backlog.execute(this.thread, () -> this.ran.add("step"));

        backlog.end();
        backlog.execute(this.thread, () -> this.ran.add("step after the end"));

        assertThat(this.skipped).containsExactly("p0", "p1");
        assertThat(this.thread.pendingTasks()).as("the empty entry the end left behind").isEqualTo(1);
        letTheThreadGoOn();
        assertThat(this.ran).as("nothing of an ended connection is run").isEmpty();
    }

    @Test
    void aStepThatIsNoPacketStaysBetweenThePacketsKeptForAfterTheEnd() throws Exception {
        keepTheThreadBusy();
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        handOver(backlog, 1, true);
        backlog.execute(this.thread, () -> this.ran.add("step"));

        backlog.end();

        letTheThreadGoOn();
        assertThat(this.ran).containsExactly("p0", "step");
    }

    // A task of the test holds the thread until the test lets it go on.
    private void keepTheThreadBusy() throws InterruptedException {
        final CountDownLatch busy = new CountDownLatch(1);
        this.thread.execute(() -> {
            busy.countDown();
            try {
                if (!this.threadMayGoOn.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("The thread was never let go on.");
                }
            } catch (final InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        });
        assertThat(busy.await(WAIT_SECONDS, TimeUnit.SECONDS)).as("the thread is busy").isTrue();
    }

    // Lets the thread go on and returns once it has run everything that waited for it.
    private void letTheThreadGoOn() throws Exception {
        this.threadMayGoOn.countDown();
        this.thread.submit(() -> { }).get(WAIT_SECONDS, TimeUnit.SECONDS);
    }

    private void handOver(final OrderedOffloadDispatcher.@NotNull Backlog backlog, final int packets,
                          final boolean keptAfterTheEnd) {
        for (int packet = 0; packet < packets; packet++) {
            final Place place = new Place("p" + packet, keptAfterTheEnd, backlog);
            backlog.park(place);
            backlog.execute(this.thread, place);
        }
    }

    // The place of one packet: says whether it was handled or skipped.
    private final class Place extends OrderedOffloadDispatcher.Backlog.Waiting<String> {

        private final String name;

        private final OrderedOffloadDispatcher.Backlog backlog;

        private Place(final @NotNull String name, final boolean keptAfterTheEnd,
                      final OrderedOffloadDispatcher.@NotNull Backlog backlog) {
            super(name, keptAfterTheEnd);
            this.name = name;
            this.backlog = backlog;
        }

        @Override
        public void run() {
            if (this.backlog.take(this) != null) {
                BacklogTurnTest.this.ran.add(this.name);
            }
        }

        @Override
        protected void skipped() {
            BacklogTurnTest.this.skipped.add(this.name);
        }
    }
}
