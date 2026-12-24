public final class LineHandler extends SimpleChannelInboundHandler<String> {

    private final Consumer<String> lines;

    public LineHandler(Consumer<String> lines) {
        this.lines = lines;
    }

    @Override
    protected void channelRead0(ChannelHandlerContext context, String line) {
        this.lines.accept(line);
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext context,
                                Throwable cause) {
        context.close();
    }
}
