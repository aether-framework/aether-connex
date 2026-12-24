private void connect() {
    CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
    Connection opened;
    try {
        opened = Connex.client(this.protocol,
                new InetSocketAddress(this.host, this.port),
                StationProtocol.MAX_FRAME_LENGTH, (phase, self) ->
                        new Station(self, ready, this.readings::stored));
    } catch (IOException | RuntimeException problem) {
        LOG.log(System.Logger.Level.WARNING, "No connection: " + problem);
        connectLater();
        return;
    }
    if (!keep(opened)) {
        return;
    }
    ready.orTimeout(5, TimeUnit.SECONDS).whenComplete((yes, failure) -> {
        if (failure != null) {
            opened.close();
            return;
        }
        this.failures.set(0);
        this.readings.online(opened);
    });
    opened.onClose(ended -> {
        ready.cancel(false);
        connectLater();
    });
    opened.send(this.login);
}
