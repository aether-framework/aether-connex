package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.timeout.ReadTimeoutException;

import java.util.function.Consumer;

/** Reports why a connection failed. */
// @start region="add-your-own-netty-handler-failures"
public final class FailureLog extends ChannelInboundHandlerAdapter {

    private final Connection connection;
    private final Consumer<String> log;

    public FailureLog(Connection connection, Consumer<String> log) {
        this.connection = connection;
        this.log = log;
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext context,
                                Throwable cause) {
        this.log.accept(switch (cause) {
            case ProtocolViolationException refused ->
                    refused.code() + " in " + this.connection.phase();
            case ReadTimeoutException silent ->
                    "silent in " + this.connection.phase();
            default -> cause.toString();
        });
    }
}
// @end
