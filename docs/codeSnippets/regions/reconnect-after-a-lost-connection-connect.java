private void connect() {
    CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
    Connection opened;
    try {
        opened = Connex.client(this.protocol,
                new InetSocketAddress(this.host, this.port),
                StationProtocol.MAX_FRAME_LENGTH, (phase, self) ->
                    new NumberedStation(self, ready, this.readings::answered));
    } catch (IOException | RuntimeException problem) {
        LOG.log(System.Logger.Level.WARNING, "No connection: " + problem);
        connectLater(Duration.ZERO);
        return;
    }
    long start = System.nanoTime();
    if (!keep(opened)) {
        return;
    }
    ready.orTimeout(5, TimeUnit.SECONDS).whenComplete((yes, failure) -> {
        if (failure != null) {
            opened.close();
            return;
        }
        this.readings.online(opened);
    });
    opened.onClose(ended -> {
        ready.cancel(false);
        connectLater(Duration.ofNanos(System.nanoTime() - start));
    });
    opened.send(this.login);
}
