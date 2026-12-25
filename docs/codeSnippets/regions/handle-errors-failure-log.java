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
