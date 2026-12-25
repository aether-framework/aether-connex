@Override
protected void initChannel(Channel accepted) {
    TlsSwitch encryption = TlsSwitch.on(accepted, this.tls,
            CryptoHandover.Role.ACCEPTOR, this.limit);
    this.connex.install(accepted, (phase, connection) ->
            this.listeners.apply(connection, encryption));
    accepted.pipeline().addLast(new ConnectionFailures(this.failures));
}
