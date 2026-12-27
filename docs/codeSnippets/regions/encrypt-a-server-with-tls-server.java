public final class SecureCollector implements AutoCloseable {

    private final TransportDriver transport = Transports.select();
    private final EventLoopGroup group =
            new MultiThreadIoEventLoopGroup(this.transport.ioHandlerFactory());
    private final ChannelFuture listening;

    public SecureCollector(InetSocketAddress address,
                           ChannelInitializer<Channel> connections)
            throws IOException {
        this.listening = new ServerBootstrap()
                .group(this.group)
                .channel(this.transport.serverChannelType())
                .childHandler(connections)
                .bind(address)
                .awaitUninterruptibly();
        if (!this.listening.isSuccess()) {
            this.group.shutdownGracefully();
            throw new IOException("Cannot listen", this.listening.cause());
        }
    }

    public int port() {
        return ((InetSocketAddress) this.listening.channel()
                .localAddress()).getPort();
    }

    @Override
    public void close() {
        this.listening.channel().close().awaitUninterruptibly();
        this.group.shutdownGracefully(0, 5, TimeUnit.SECONDS)
                .awaitUninterruptibly();
    }
}
