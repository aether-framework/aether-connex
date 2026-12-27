package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.examples.docs.diagnose.FailureLog;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.ChannelPipeline;
import io.netty.handler.timeout.ReadTimeoutHandler;

import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.BiConsumer;

/** Puts three handlers of the application around the handlers of Connex. */
final class HandlerInitializer extends ChannelInitializer<Channel> {

    private final ConnexChannel connex;
    private final ListenerFactory listeners;
    private final long silenceMillis;
    private final LongAdder received;
    private final LongAdder sent;
    private final BiConsumer<String, Throwable> log;

    HandlerInitializer(final ConnexChannel connex, final ListenerFactory listeners, final long silenceMillis,
                       final LongAdder received, final LongAdder sent, final BiConsumer<String, Throwable> log) {
        this.connex = connex;
        this.listeners = listeners;
        this.silenceMillis = silenceMillis;
        this.received = received;
        this.sent = sent;
        this.log = log;
    }

    // @start region="add-your-own-netty-handler-install"
    @Override
    protected void initChannel(Channel channel) {
        ChannelPipeline pipeline = channel.pipeline();
        pipeline.addLast(PipelineSlots.userSlot("silence"),
                new ReadTimeoutHandler(this.silenceMillis,
                        TimeUnit.MILLISECONDS));
        Connection connection = this.connex.install(channel, this.listeners);
        pipeline.addBefore(PipelineSlots.PACKET_DISPATCHER,
                PipelineSlots.USER_HANDLER,
                new FrameCounter(this.received, this.sent));
        pipeline.addLast(PipelineSlots.userSlot("failures"),
                new FailureLog(connection, this.log));
    }
    // @end
}
