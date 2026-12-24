package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.compression.CompressionStage;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPromise;

/** Compresses the packets of one connection behind the last uncompressed one. */
// @start region="compress-packets-write"
public final class CompressionHandler extends ChannelDuplexHandler {

    private final CompressionStage stage = new CompressionStage(
            ReportProtocol.THRESHOLD, ReportProtocol.MAX_PACKET_LENGTH);
    private boolean begun;
    private boolean refused;
    private ChannelHandlerContext context;

    @Override
    public void handlerAdded(ChannelHandlerContext added) {
        this.context = added;
    }

    public void begin() {
        beginAfter(() -> { });
    }

    /** Sends the last uncompressed packet, and begins directly behind it. */
    public void beginAfter(Runnable lastPacket) {
        if (this.context.executor().inEventLoop()) {
            lastPacket.run();
            this.begun = true;
        } else {
            this.context.executor().execute(() -> beginAfter(lastPacket));
        }
    }

    @Override
    public void write(ChannelHandlerContext context, Object message,
                      ChannelPromise promise) {
        if (this.begun && message instanceof ByteBuf packet) {
            context.write(this.stage.compress(packet), promise);
        } else {
            context.write(message, promise);
        }
    }
    // @end

    // @start region="compress-packets-read"
    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        if (!this.begun || !(message instanceof ByteBuf frame)) {
            context.fireChannelRead(message);
            return;
        }
        if (this.refused) {
            frame.release();
            return;
        }
        ByteBuf packet;
        try {
            packet = this.stage.decompress(frame);
        } catch (ProtocolViolationException violation) {
            this.refused = true;
            context.channel().config().setAutoRead(false);
            context.fireExceptionCaught(violation);
            context.close();
            return;
        }
        context.fireChannelRead(packet);
    }
    // @end
}
