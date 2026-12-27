@Override
protected void initChannel(Channel accepted) {
    CryptoInstaller.handOverBeforeInstalling(accepted, this.protocol,
            this.tls, CryptoHandover.Role.ACCEPTOR);
    Predicate<Login> admitted = login ->
            ClientCertificates.belongsTo(accepted, login)
                    && this.known.test(login);
    this.connex.install(accepted, (phase, connection) ->
            new Collector(connection, admitted, this.store));
    accepted.pipeline().addLast(new ConnectionFailures(this.failures));
}
