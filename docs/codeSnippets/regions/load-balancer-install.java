@Override
protected void initChannel(Channel accepted) {
    accepted.pipeline().addLast(new ProxyLine(this.door, this::install));
}

private void install(Channel accepted, InetAddress station) {
    CryptoInstaller.handOverBeforeInstalling(accepted, this.protocol,
            this.tls, CryptoHandover.Role.ACCEPTOR);
    this.connex.install(accepted, (phase, connection) -> {
        connection.attributes().set(
                ConnectionLimits.STATION_ADDRESS, station);
        return this.door.listenerFor(phase, connection);
    });
    accepted.pipeline().addLast(new ConnectionFailures(this.failures));
}
