package de.splatgames.aether.connex.examples.docs.tls;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;

import java.util.function.Consumer;

/** The last handler of a pipeline: hands on why a connection failed, and closes it. */
// @start region="encrypt-a-server-with-tls-failures"
public final class ConnectionFailures extends ChannelInboundHandlerAdapter {

    private final Consumer<Throwable> report;

    public ConnectionFailures(Consumer<Throwable> report) {
        this.report = report;
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext context,
                                Throwable cause) {
        this.report.accept(cause);
        context.close();
    }
}
// @end
