package de.splatgames.aether.connex.architecture.fixtures.pipeline;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.util.concurrent.EventExecutorGroup;

// A deliberate violation of INSTALL_ALWAYS_NAMES_ITS_SLOT through the executor-group overload:
// addLast(EventExecutorGroup, ChannelHandler...) still has no name parameter, and an
// ArchUnit clause naming the wrong overload string matches nothing and reports silently, so this
// overload needs its own fixture rather than trusting the addLast(ChannelHandler...) fixture to
// stand in for it. It lives under src/test/java, out of the rule's own DoNotIncludeTests import,
// and PipelineInstallTest imports it explicitly.
public final class ExecutorAddLastAnonymousInstallFixture {

    private ExecutorAddLastAnonymousInstallFixture() {
    }

    public static void install(final ChannelPipeline pipeline, final EventExecutorGroup group,
                                final ChannelHandler handler) {
        pipeline.addLast(group, handler);
    }
}
