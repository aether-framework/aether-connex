public final class SecureStation implements AutoCloseable {

    private final Protocol protocol =
            SecureProtocol.create(SecurityLevel.ENCRYPTED);
    private final ConnexChannel connex = ConnexChannel.forProtocol(
            this.protocol, PacketDirection.TO_INITIATOR,
            StationProtocol.MAX_FRAME_LENGTH);
    private final TransportDriver transport = Transports.select();
    private final EventLoopGroup group =
            new MultiThreadIoEventLoopGroup(1,
                    this.transport.ioHandlerFactory());
    private final CryptoStage tls;

    public SecureStation(CryptoStage tls) {
        this.tls = tls;
    }

    @Override
    public void close() {
        this.group.shutdownGracefully(0, 5, TimeUnit.SECONDS)
                .awaitUninterruptibly();
    }
