package de.splatgames.aether.connex.examples.docs.tls;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.ChannelPromise;

/** Plays somebody on the way: the first packet of the station arrives with version 1. */
final class ChangedVersion extends ChannelOutboundHandlerAdapter {

    @Override
    public void write(final ChannelHandlerContext context, final Object message, final ChannelPromise promise) {
        final ByteBuf frame = (ByteBuf) message;
        frame.setByte(frame.writerIndex() - 1, 1);
        context.pipeline().remove(this);
        context.write(frame, promise);
    }
}
