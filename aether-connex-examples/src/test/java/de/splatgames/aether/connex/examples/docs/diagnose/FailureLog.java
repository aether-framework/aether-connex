package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.timeout.ReadTimeoutException;

import javax.net.ssl.SSLException;
import java.io.IOException;
import java.util.function.BiConsumer;

/** Stands behind the handlers of the library, writes down why a connection failed, and ends it. */
// @start region="handle-errors-failure-log"
public final class FailureLog extends ChannelInboundHandlerAdapter {

    private final Connection connection;
    private final BiConsumer<String, Throwable> log;

    public FailureLog(Connection connection,
                      BiConsumer<String, Throwable> log) {
        this.connection = connection;
        this.log = log;
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
        switch (cause) {
            case ProtocolViolationException refused -> this.log.accept(
                    refused.getMessage() + " " + this.connection, null);
            case DecoderException tls
                    when tls.getCause() instanceof SSLException ->
                    this.log.accept("TLS refused " + this.connection, null);
            case SSLException tls ->
                    this.log.accept("TLS refused " + this.connection, null);
            case IOException lost -> this.log.accept(
                    "Lost " + this.connection + ": " + lost.getMessage(), null);
            case ReadTimeoutException silent ->
                    this.log.accept("Silent " + this.connection, null);
            default -> this.log.accept(
                    "Failure in our own code, " + this.connection, cause);
        }
        ctx.close();
    }
}
// @end
