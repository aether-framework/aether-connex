public final class ProxyLine extends ByteToMessageDecoder {

    private static final int MAX_LINE_BYTES = 107;

    private final Doorkeeper door;
    private final BiConsumer<Channel, InetAddress> install;

    public ProxyLine(Doorkeeper door,
                     BiConsumer<Channel, InetAddress> install) {
        this.door = door;
        this.install = install;
    }

    @Override
    public void handlerAdded(ChannelHandlerContext context) {
        this.door.watch(context.channel());
    }

    @Override
    protected void decode(ChannelHandlerContext context, ByteBuf in,
                          List<Object> out) {
        int bytes = in.bytesBefore(
                Math.min(in.readableBytes(), MAX_LINE_BYTES), (byte) '\n');
        if (bytes < 0 && in.readableBytes() < MAX_LINE_BYTES) {
            return;
        }
        InetAddress station = bytes < 0 ? null : stationIn(
                in.readString(bytes + 1, StandardCharsets.US_ASCII));
        if (station == null) {
            in.skipBytes(in.readableBytes());
            context.close();
            return;
        }
        this.install.accept(context.channel(), station);
        // What follows the line starts at the head, so that TLS sees it first.
        ByteBuf rest = in.readRetainedSlice(in.readableBytes());
        ChannelPipeline pipeline = context.pipeline();
        pipeline.remove(this);
        pipeline.fireChannelRead(rest);
        pipeline.fireChannelReadComplete();
    }

    private static InetAddress stationIn(String line) {
        String[] words = line.trim().split(" ");
        if (words.length != 6 || !words[0].equals("PROXY")
                || !words[1].equals("TCP4") && !words[1].equals("TCP6")) {
            return null;
        }
        try {
            return InetAddress.ofLiteral(words[2]);
        } catch (IllegalArgumentException noAddress) {
            return null;
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext context,
                                Throwable cause) {
        context.fireExceptionCaught(cause);
        context.close();
    }
}
