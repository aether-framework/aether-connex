package de.splatgames.aether.connex.examples.docs.threads;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.concurrent.Future;

import java.util.concurrent.TimeUnit;

/** Closes a connection whose peer has not caught up with what was sent to it within a time limit. */
// @start region="when-packets-arrive-too-fast-guard"
public final class SlowReaderGuard extends ChannelInboundHandlerAdapter {

    private final long limitMillis;
    private Future<?> closing;

    public SlowReaderGuard(long limitMillis) {
        this.limitMillis = limitMillis;
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext context) {
        if (this.closing != null) {
            this.closing.cancel(false);
            this.closing = null;
        }
        if (!context.channel().isWritable()) {
            this.closing = context.executor().schedule(
                    () -> context.close(),
                    this.limitMillis, TimeUnit.MILLISECONDS);
        }
        context.fireChannelWritabilityChanged();
    }
}
// @end
