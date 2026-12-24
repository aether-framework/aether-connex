public Connection connect(InetSocketAddress address,
                          ListenerFactory listeners)
        throws InterruptedException {
    Channel channel = new Bootstrap()
            .group(this.group)
            .channel(this.transport.clientChannelType())
            .option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5_000)
            .option(ChannelOption.AUTO_READ, false)
            .handler(new ChannelInboundHandlerAdapter())
            .connect(address).sync().channel();
    return channel.eventLoop().submit(() -> {
        Connection connection = this.connex.install(channel, listeners);
        channel.config().setAutoRead(true);
        return connection;
    }).sync().getNow();
}
