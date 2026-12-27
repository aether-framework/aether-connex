@Override
public void channelRead(ChannelHandlerContext context, Object message) {
    if (!this.begun || !(message instanceof ByteBuf frame)) {
        context.fireChannelRead(message);
        return;
    }
    if (this.refused) {
        frame.release();
        return;
    }
    ByteBuf packet;
    try {
        packet = this.stage.decompress(frame);
    } catch (ProtocolViolationException violation) {
        this.refused = true;
        context.channel().config().setAutoRead(false);
        context.fireExceptionCaught(violation);
        context.close();
        return;
    }
    context.fireChannelRead(packet);
}
