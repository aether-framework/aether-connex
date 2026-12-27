package de.splatgames.aether.connex.examples.docs.testing;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.util.ReferenceCountUtil;

/** Discards what arrives while the collector is paused. */
// @start region="find-a-buffer-leak-handler"
public final class PauseHandler extends ChannelInboundHandlerAdapter {

    private volatile boolean paused;

    public void pause(boolean paused) {
        this.paused = paused;
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        if (this.paused) {
            ReferenceCountUtil.release(message);
            return;
        }
        context.fireChannelRead(message);
    }
}
// @end
