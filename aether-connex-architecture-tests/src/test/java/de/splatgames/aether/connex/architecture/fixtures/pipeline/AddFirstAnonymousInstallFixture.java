package de.splatgames.aether.connex.architecture.fixtures.pipeline;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;

// A deliberate violation of INSTALL_ALWAYS_NAMES_ITS_SLOT through the other single-argument
// overload the rule names: addFirst(ChannelHandler...) generates a name exactly as addLast does.
// It lives under src/test/java, which ImportOption.DoNotIncludeTests keeps out of the rule's own
// import, and PipelineInstallTest imports it explicitly.
public final class AddFirstAnonymousInstallFixture {

    private AddFirstAnonymousInstallFixture() {
    }

    public static void install(final ChannelPipeline pipeline, final ChannelHandler handler) {
        pipeline.addFirst(handler);
    }
}
