private final TransportDriver transport = Transports.select();
private final EventLoopGroup group =
        new MultiThreadIoEventLoopGroup(1,
                this.transport.ioHandlerFactory());

@Override
public void close() {
    this.group.shutdownGracefully(0, 5, TimeUnit.SECONDS)
            .awaitUninterruptibly();
}
