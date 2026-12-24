public Connection connect(String host, int port, ListenerFactory listeners,
                          Consumer<Throwable> failures)
        throws IOException, InterruptedException, ExecutionException {
    Channel channel = open(host, port);
    return channel.eventLoop().submit(() -> {
        CryptoInstaller.handOverBeforeInstalling(channel, this.protocol,
                this.tls, CryptoHandover.Role.INITIATOR);
        Connection connection = this.connex.install(channel, listeners);
        channel.pipeline().addLast(new ConnectionFailures(failures));
        channel.config().setAutoRead(true);
        return connection;
    }).get();
}
