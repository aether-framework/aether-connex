public final class PauseHandler extends ChannelInboundHandlerAdapter {

    private volatile boolean paused;

    public void pause(boolean paused) {
        this.paused = paused;
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object message) {
        if (this.paused) {
            ReferenceCountUtil.release(message);
            return;
        }
        context.fireChannelRead(message);
    }
}
