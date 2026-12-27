public CollectorServer(InetSocketAddress address,
                       ListenerFactory listeners)
        throws InterruptedException {
    this.connex = ConnexChannel.forProtocol(StationProtocol.create(),
            PacketDirection.TO_ACCEPTOR,
            StationProtocol.MAX_FRAME_LENGTH);
    TransportDriver transport = Transports.select();
    this.group = new MultiThreadIoEventLoopGroup(
            transport.ioHandlerFactory());
    try {
        this.listening = new ServerBootstrap()
                .group(this.group)
                .channel(transport.serverChannelType())
                .option(ChannelOption.SO_BACKLOG, 256)
                .childOption(ChannelOption.SO_KEEPALIVE, true)
                .childHandler(new ChannelInitializer<Channel>() {
                    @Override
                    protected void initChannel(Channel channel) {
                        connex.install(channel, listeners);
                    }
                })
                .bind(address).sync().channel();
    } catch (Throwable failure) {
        this.group.shutdownGracefully();
        throw failure;
    }
}
