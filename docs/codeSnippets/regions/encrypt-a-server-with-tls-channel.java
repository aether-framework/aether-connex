final class CollectorChannel extends ChannelInitializer<Channel> {

    private final Protocol protocol =
            SecureProtocol.create(SecurityLevel.ENCRYPTED);
    private final ConnexChannel connex = ConnexChannel.forProtocol(
            this.protocol, PacketDirection.TO_ACCEPTOR,
            StationProtocol.MAX_FRAME_LENGTH);
    private final CryptoStage tls;
    private final ListenerFactory listeners;
    private final Consumer<String> failures;

    CollectorChannel(CryptoStage tls, ListenerFactory listeners,
                     Consumer<String> failures) {
        this.tls = tls;
        this.listeners = listeners;
        this.failures = failures;
    }

    @Override
    protected void initChannel(Channel accepted) {
        CryptoInstaller.handOverBeforeInstalling(accepted, this.protocol,
                this.tls, CryptoHandover.Role.ACCEPTOR);
        this.connex.install(accepted, this.listeners);
        accepted.pipeline().addLast(new ConnectionFailures(this.failures));
    }
}
