package de.splatgames.aether.connex.examples.docs.netty;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.SimpleChannelInboundHandler;

import java.util.function.Consumer;

/** Receives the lines of one station. */
// @start region="hand-a-connection-to-another-protocol-lines"
public final class LineHandler extends SimpleChannelInboundHandler<String> {

    private final Consumer<String> lines;

    public LineHandler(Consumer<String> lines) {
        this.lines = lines;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext context, String line) {
        this.lines.accept(line);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext context,
                                Throwable cause) {
        context.close();
    }
}
// @end
