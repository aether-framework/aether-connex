package de.splatgames.aether.connex.examples.docs.netty;

import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

import java.util.concurrent.atomic.LongAdder;

/** Counts the bytes of whole frames, without their length, in both directions. */
// @start region="add-your-own-netty-handler-counter"
public final class FrameCounter extends ChannelDuplexHandler {

    private final LongAdder received;
    private final LongAdder sent;

    public FrameCounter(LongAdder received, LongAdder sent) {
        this.received = received;
        this.sent = sent;
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object frame) {
        this.received.add(((ByteBuf) frame).readableBytes());
        context.fireChannelRead(frame);
    }

    @Override
    public void write(ChannelHandlerContext context, Object frame,
                      ChannelPromise promise) {
        this.sent.add(((ByteBuf) frame).readableBytes());
        context.write(frame, promise);
    }
}
// @end
