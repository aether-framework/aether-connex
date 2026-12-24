public final class CompressionHandler extends ChannelDuplexHandler {

    private final CompressionStage stage = new CompressionStage(
            ReportProtocol.THRESHOLD, ReportProtocol.MAX_PACKET_LENGTH);
    private boolean begun;
    private boolean refused;

    public void begin() {
        this.begun = true;
    }

    @Override
    public void write(ChannelHandlerContext context, Object message,
                      ChannelPromise promise) {
        if (this.begun && message instanceof ByteBuf packet) {
            context.write(this.stage.compress(packet), promise);
        } else {
            context.write(message, promise);
        }
    }
