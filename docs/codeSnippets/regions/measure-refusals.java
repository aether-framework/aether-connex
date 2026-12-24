static final class RefusalCounter extends ChannelInboundHandlerAdapter {

    private final StationCounters counters;

    RefusalCounter(StationCounters counters) {
        this.counters = counters;
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx,
                                Throwable cause) {
        if (cause instanceof ProtocolViolationException refusal) {
            this.counters.refused(refusal.code());
        }
        ctx.fireExceptionCaught(cause);
    }
}
