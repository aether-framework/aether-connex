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
