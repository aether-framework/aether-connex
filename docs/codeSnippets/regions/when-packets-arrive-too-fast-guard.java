public final class SlowReaderGuard extends ChannelInboundHandlerAdapter {

    private final long limitMillis;
    private Future<?> closing;

    public SlowReaderGuard(long limitMillis) {
        this.limitMillis = limitMillis;
    }

    @Override
    public void channelWritabilityChanged(ChannelHandlerContext context) {
        if (this.closing != null) {
            this.closing.cancel(false);
            this.closing = null;
        }
        if (!context.channel().isWritable()) {
            this.closing = context.executor().schedule(
                    () -> context.close(),
                    this.limitMillis, TimeUnit.MILLISECONDS);
        }
        context.fireChannelWritabilityChanged();
    }
}
