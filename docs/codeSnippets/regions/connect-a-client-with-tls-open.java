public Channel open(String host, int port)
        throws IOException, InterruptedException {
    ChannelFuture connected = new Bootstrap()
            .group(this.group)
            .channel(this.transport.clientChannelType())
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5_000)
            .option(ChannelOption.AUTO_READ, false)
            .handler(new ChannelInboundHandlerAdapter())
            .connect(new InetSocketAddress(host, port));
    try {
        connected.await();
    } catch (InterruptedException stopped) {
        connected.channel().close();
        throw stopped;
    }
    if (!connected.isSuccess()) {
        throw new IOException("Cannot connect", connected.cause());
    }
    return connected.channel();
}
