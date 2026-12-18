package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.testkit.GreetingConversation.Heard;
import de.splatgames.aether.connex.testkit.GreetingConversation.Hello;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TierShutdownTest {

    private static final long DEATH_BOUND_MILLIS = 120_000L;

    @Test
    void shuttingDownTheLocalTierEndsEveryThreadItsEventLoopsRanOn() throws Exception {
        final LocalTier tier = new LocalTier();
        try {
            final Heard heard = new Heard();
            tier.connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                    GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);
            tier.initiatorSide().send(new Hello("ada"));
            tier.awaitUntil(() -> !heard.names().isEmpty());

            assertEveryLoopThreadDiesWith(tier::closeTheTier, heard);
        } finally {
            // closeTheTier() above already shut this tier down on the passing path; calling it again
            // here is a no-op then, and is what keeps a failed assertion above from leaking this
            // tier's non-daemon threads into every test that runs after this one in the same JVM.
            tier.closeTheTier();
        }
    }

    @Test
    void shuttingDownTheSocketTierEndsEveryThreadItsEventLoopsRanOn() throws Exception {
        final SocketTier tier = new SocketTier();
        try {
            final Heard heard = new Heard();
            tier.connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                    GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);
            tier.initiatorSide().send(new Hello("ada"));
            tier.awaitUntil(() -> !heard.names().isEmpty());

            assertEveryLoopThreadDiesWith(tier::closeTheTier, heard);
        } finally {
            tier.closeTheTier();
        }
    }

    @Test
    void aFailureBetweenConnectAndCloseTheTierStillEndsEveryLoopThreadRatherThanLeakingIt()
            throws InterruptedException {
        final LocalTier tier = new LocalTier();
        final Heard heard = new Heard();
        List<Thread> loopThreads = List.of();
        try {
            tier.connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                    GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);
            tier.initiatorSide().send(new Hello("ada"));
            tier.awaitUntil(() -> !heard.names().isEmpty());
            loopThreads = threadsNamedWith(poolPrefixOf(heard.deliveredOn().getName()));

            try {
                // Standing in for whatever assertion between a connect and a closeTheTier could fail:
                // the point of this test is that a failure here must not leak the tier's threads.
                assertThat(false).as("a deliberate failure, not a real defect in the tier").isTrue();
            } finally {
                tier.closeTheTier();
            }
        } catch (final AssertionError expected) {
            // Caught rather than propagated: this test asserts on what happens after the failure,
            // not on the failure itself.
        }

        for (final Thread loop : loopThreads) {
            loop.join(DEATH_BOUND_MILLIS);
        }
        assertThat(loopThreads.stream().filter(Thread::isAlive).toList())
                .as("a failure that happens before closeTheTier() runs must not leave this tier's "
                        + "non-daemon threads running for the rest of this virtual machine")
                .isEmpty();
    }

    @Test
    void theEmbeddedTierDeliversOnTheCallingThreadSoItStartsNoEventLoopThatCouldBeLeftRunning() {
        final EmbeddedTier tier = new EmbeddedTier();
        final Heard heard = new Heard();
        try {
            tier.connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                    GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

            tier.initiatorSide().send(new Hello("ada"));

            assertThat(heard.deliveredOn())
                    .as("nothing but the test's own thread ran the conversation, so this tier has no "
                            + "loop to shut down and none it can leave behind")
                    .isSameAs(Thread.currentThread());
        } finally {
            tier.closeTheTier();
        }
    }

    private static void assertEveryLoopThreadDiesWith(final @NotNull Runnable shutdown,
                                                      final @NotNull Heard heard) throws InterruptedException {
        final Thread delivered = heard.deliveredOn();
        assertThat(delivered)
                .as("the packet arrived on an event loop thread this tier started")
                .isNotNull()
                .isNotSameAs(Thread.currentThread());
        final List<Thread> loopThreads = threadsNamedWith(poolPrefixOf(delivered.getName()));
        assertThat(loopThreads)
                .as("every thread of the group the tier started, found by the pool its delivery ran on")
                .isNotEmpty()
                .contains(delivered);

        shutdown.run();

        for (final Thread loop : loopThreads) {
            loop.join(DEATH_BOUND_MILLIS);
        }
        assertThat(loopThreads.stream().filter(Thread::isAlive).toList())
                .as("a loop still running after the tier shut down would outlive the test, and its "
                        + "threads are not daemon threads")
                .isEmpty();
    }

    private static @NotNull String poolPrefixOf(final @NotNull String threadName) {
        final int lastDash = threadName.lastIndexOf('-');
        assertThat(lastDash)
                .as("an event loop thread is named after its pool, its group and its index: %s", threadName)
                .isPositive();
        return threadName.substring(0, lastDash + 1);
    }

    private static @NotNull List<Thread> threadsNamedWith(final @NotNull String prefix) {
        final List<Thread> matching = new ArrayList<>();
        for (final Thread running : Thread.getAllStackTraces().keySet()) {
            if (running.getName().startsWith(prefix)) {
                matching.add(running);
            }
        }
        return matching;
    }

    private static final class LocalTier extends LocalProtocolTest {
    }

    private static final class SocketTier extends SocketProtocolTest {
    }

    private static final class EmbeddedTier extends EmbeddedProtocolTest {
    }
}
