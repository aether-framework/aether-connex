private final ConnexChannel connex = ConnexChannel.forProtocol(
        StationProtocol.create(), PacketDirection.TO_INITIATOR,
        StationProtocol.MAX_FRAME_LENGTH);
private final TransportDriver transport = Transports.select();
private final EventLoopGroup group = new MultiThreadIoEventLoopGroup(
        1, this.transport.ioHandlerFactory());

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
    try {
        return channel.eventLoop().submit(() -> {
            Connection connection =
                    this.connex.install(channel, listeners);
            channel.config().setAutoRead(true);
            return connection;
        }).sync().getNow();
    } catch (Throwable failure) {
        channel.close();
        throw failure;
    }
}
