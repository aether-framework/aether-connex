public final class CompressionHandler extends ChannelDuplexHandler {

    private final CompressionStage stage = new CompressionStage(
            ReportProtocol.THRESHOLD, ReportProtocol.MAX_PACKET_LENGTH);
    private boolean begun;
    private boolean refused;
    private ChannelHandlerContext context;

    @Override
    public void handlerAdded(ChannelHandlerContext added) {
        this.context = added;
    }

    public void begin() {
        beginAfter(() -> { });
    }

    /** Sends the last uncompressed packet, and begins directly behind it. */
    public void beginAfter(Runnable lastPacket) {
        if (this.context.executor().inEventLoop()) {
            lastPacket.run();
            this.begun = true;
        } else {
            this.context.executor().execute(() -> beginAfter(lastPacket));
        }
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
