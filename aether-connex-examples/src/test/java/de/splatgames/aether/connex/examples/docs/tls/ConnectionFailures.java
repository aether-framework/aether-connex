package de.splatgames.aether.connex.examples.docs.tls;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.ssl.NotSslRecordException;

import java.util.function.Consumer;

/** The last handler of a pipeline: reports in one line why a connection failed, and closes it. */
// @start region="encrypt-a-server-with-tls-failures"
public final class ConnectionFailures extends ChannelInboundHandlerAdapter {

    private final Consumer<String> report;

    public ConnectionFailures(Consumer<String> report) {
        this.report = report;
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext context,
                                Throwable cause) {
        this.report.accept(line(cause));
        context.close();
    }

    /** One short line without the bytes that the peer sent. */
    static String line(Throwable failure) {
        Throwable cause = failure instanceof DecoderException
                && failure.getCause() != null ? failure.getCause() : failure;
        if (cause instanceof NotSslRecordException) {
            return "The peer did not send TLS";
        }
        String text = cause.toString().replaceAll("\\p{Cntrl}", " ");
        return text.substring(0, Math.min(300, text.length()));
    }
}
// @end
