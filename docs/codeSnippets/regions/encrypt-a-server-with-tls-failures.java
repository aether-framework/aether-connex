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
