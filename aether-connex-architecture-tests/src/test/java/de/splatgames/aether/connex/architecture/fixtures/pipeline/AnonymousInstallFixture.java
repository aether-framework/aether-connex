package de.splatgames.aether.connex.architecture.fixtures.pipeline;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelPipeline;

// A deliberate violation of INSTALL_ALWAYS_NAMES_ITS_SLOT: the overload it calls has no name parameter,
// so Netty generates one and no constant addresses the handler afterwards. It lives under
// src/test/java, which ImportOption.DoNotIncludeTests keeps out of the rule's own import, and
// PipelineInstallTest imports it explicitly.
public final class AnonymousInstallFixture {

    private AnonymousInstallFixture() {
    }

    public static void install(final ChannelPipeline pipeline, final ChannelHandler handler) {
        pipeline.addLast(handler);
    }
}
