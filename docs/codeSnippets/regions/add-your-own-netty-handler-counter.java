public final class FrameCounter extends ChannelDuplexHandler {

    private final LongAdder received;
    private final LongAdder sent;

    public FrameCounter(LongAdder received, LongAdder sent) {
        this.received = received;
        this.sent = sent;
    }

    @Override
    public void channelRead(ChannelHandlerContext context, Object frame) {
        this.received.add(((ByteBuf) frame).readableBytes());
        context.fireChannelRead(frame);
    }

    @Override
    public void write(ChannelHandlerContext context, Object frame,
                      ChannelPromise promise) {
        this.sent.add(((ByteBuf) frame).readableBytes());
        context.write(frame, promise);
    }
}
