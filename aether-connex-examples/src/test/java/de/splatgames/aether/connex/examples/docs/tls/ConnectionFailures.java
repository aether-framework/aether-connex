package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.ssl.NotSslRecordException;

import java.io.IOException;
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
        boolean safe = cause instanceof ProtocolViolationException
                || cause instanceof IOException;
        String text = (safe ? cause.toString() : place(cause))
                .replaceAll("\\P{Print}", " ");
        return text.substring(0, Math.min(300, text.length()));
    }

    /** Other texts can quote a packet, so only the class and the place. */
    private static String place(Throwable cause) {
        StackTraceElement[] stack = cause.getStackTrace();
        return cause.getClass().getName()
                + (stack.length == 0 ? "" : " at " + stack[0]);
    }
}
// @end
