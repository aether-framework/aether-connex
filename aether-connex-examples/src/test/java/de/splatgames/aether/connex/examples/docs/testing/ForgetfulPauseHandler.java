package de.splatgames.aether.connex.examples.docs.testing;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

/** The mistake of the page: what arrives is neither passed on nor released. */
final class ForgetfulPauseHandler extends ChannelInboundHandlerAdapter {

    // @start region="find-a-buffer-leak-mistake"
    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        // The collector is paused, so the message is ignored.
    }
    // @end
}
