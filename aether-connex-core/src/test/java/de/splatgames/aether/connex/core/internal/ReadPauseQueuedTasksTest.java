package de.splatgames.aether.connex.core.internal;

import io.netty.channel.DefaultEventLoop;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Whether a listener on the event loop may have queued a task, read from the event loop's own count
 * of waiting tasks.
 */
class ReadPauseQueuedTasksTest {

    @Test
    void aListenerThatQueuedNothingNeedsNoPauseAndOneThatQueuedATaskDoes() throws Exception {
        final DefaultEventLoop loop = new DefaultEventLoop();
        try {
            final boolean[] answers = loop.submit(() -> {
                final int before = ReadPause.waitingTasks(loop);
                final boolean idle = ReadPause.mayHaveQueued(loop, before);
                loop.execute(() -> { });
                final boolean queued = ReadPause.mayHaveQueued(loop, before);
                return new boolean[] {idle, queued};
            }).get(10, TimeUnit.SECONDS);

            assertThat(answers[0]).as("nothing queued").isFalse();
            assertThat(answers[1]).as("a task queued through execute").isTrue();
        } finally {
            loop.shutdownGracefully(0, 0, TimeUnit.MILLISECONDS).await(10, TimeUnit.SECONDS);
        }
    }

    @Test
    void anEventLoopThatDoesNotReportItsTasksAlwaysNeedsAPause() {
        final EmbeddedChannel channel = new EmbeddedChannel();
        try {
            final int before = ReadPause.waitingTasks(channel.eventLoop());

            assertThat(before).isEqualTo(-1);
            assertThat(ReadPause.mayHaveQueued(channel.eventLoop(), before)).isTrue();
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
