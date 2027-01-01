package de.splatgames.aether.connex.core.internal;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What ends a suspension of a connection's backlog, and what does not.
 *
 * <p>A listener on the offload thread suspends the backlog when it asks for a phase that holds frames
 * back, and the event loop ends the suspension when it takes the waiting packets back. The two run on
 * different threads. The cases here place the second thread's step inside the first one's by hand, so
 * that the order is the same in every run.
 */
class BacklogSuspensionTest {

    @Test
    void aReclaimEndsTheSuspensionItStartedUnder() {
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        final Place first = new Place("first", backlog);
        backlog.park(first);
        backlog.suspend();
        final List<Object> takenBack = new ArrayList<>();

        backlog.reclaim((place, packet) -> takenBack.add(packet));

        assertThat(takenBack).containsExactly("first");
        assertThat(backlog.isSuspended()).isFalse();
    }

    @Test
    void aSuspensionAskedForWhileAReclaimWalksIsStillThereAfterIt() {
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        final Place first = new Place("first", backlog);
        backlog.park(first);
        backlog.suspend();

        // The listener's second request arrives while the event loop is in the walk for the first.
        backlog.reclaim((place, packet) -> backlog.suspend());

        assertThat(backlog.isSuspended()).as("the request made during the walk").isTrue();
        final Place second = new Place("second", backlog);
        backlog.park(second);
        second.run();
        assertThat(second.taken).as("a task that ran under the second request took nothing").isEmpty();

        final List<Object> takenBack = new ArrayList<>();
        backlog.reclaim((place, packet) -> takenBack.add(packet));

        assertThat(takenBack).containsExactly("second");
        assertThat(backlog.isSuspended()).isFalse();
    }

    @Test
    void aSuspensionAskedForWhileAReclaimWithoutOneWalksIsStillThereAfterIt() {
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        backlog.park(new Place("first", backlog));

        backlog.reclaim((place, packet) -> backlog.suspend());

        assertThat(backlog.isSuspended()).isTrue();
    }

    @Test
    void aSuspensionTakenBackLetsTheTasksTakeTheirPacketsAgain() {
        final OrderedOffloadDispatcher.Backlog backlog = new OrderedOffloadDispatcher.Backlog();
        final Place first = new Place("first", backlog);
        backlog.park(first);
        backlog.suspend();

        backlog.resume();
        first.run();

        assertThat(backlog.isSuspended()).isFalse();
        assertThat(first.taken).containsExactly("first");
    }

    /** A place whose task records what it took. */
    private static final class Place extends OrderedOffloadDispatcher.Backlog.Waiting<String> {

        private final OrderedOffloadDispatcher.Backlog backlog;

        private final List<String> taken = new ArrayList<>();

        private Place(final @NotNull String packet, final OrderedOffloadDispatcher.@NotNull Backlog backlog) {
            super(packet, false);
            this.backlog = backlog;
        }

        @Override
        public void run() {
            final String packet = this.backlog.take(this);
            if (packet != null) {
                this.taken.add(packet);
            }
        }
    }
}
