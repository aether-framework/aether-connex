package de.splatgames.aether.connex.architecture.fixtures.pipeline;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;
import io.netty.util.concurrent.EventExecutorGroup;

// A deliberate violation of INSTALL_ALWAYS_NAMES_ITS_SLOT through the fourth and last overload the
// rule names: addFirst(EventExecutorGroup, ChannelHandler...). Exercised on its own for the same
// reason ExecutorAddLastAnonymousInstallFixture is: an ArchUnit clause built over a method
// description string that does not resolve to a real method matches nothing and fails silently,
// and nothing else in this suite calls this overload at all. It lives under src/test/java, out of
// the rule's own DoNotIncludeTests import, and PipelineInstallTest imports it explicitly.
public final class ExecutorAddFirstAnonymousInstallFixture {

    private ExecutorAddFirstAnonymousInstallFixture() {
    }

    public static void install(final ChannelPipeline pipeline, final EventExecutorGroup group,
                                final ChannelHandler handler) {
        pipeline.addFirst(group, handler);
    }
}
