@Override
protected void decode(ChannelHandlerContext context, ByteBuf in,
                      List<Object> out) {
    int bytes = in.bytesBefore(
            Math.min(in.readableBytes(), MAX_LINE_BYTES), (byte) '\n');
    if (bytes < 0 && in.readableBytes() < MAX_LINE_BYTES) {
        return;
    }
    String[] words = bytes < 0 ? new String[0] : in.readString(
            bytes + 1, StandardCharsets.US_ASCII).trim().split(" ");
    if (words.length != 6 || !words[0].equals("PROXY")) {
        in.skipBytes(in.readableBytes());
        context.close();
        return;
    }
    InetAddress station = InetAddress.ofLiteral(words[2]);
    this.connex.install(context.channel(), (phase, connection) -> {
        connection.attributes().set(STATION_ADDRESS, station);
        return this.listeners.listenerFor(phase, connection);
    });
    context.pipeline().remove(this);
}
