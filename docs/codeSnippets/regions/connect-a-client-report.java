public static ReadingStored report(InetSocketAddress collector,
                                   Login login, Reading reading)
        throws Exception {
    CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
    CompletableFuture<ReadingStored> stored = new CompletableFuture<>();

    Connection connection = Connex.client(StationProtocol.create(),
            collector, StationProtocol.MAX_FRAME_LENGTH,
            (phase, self) -> new Station(self, ready, stored::complete));
    try {
        connection.onClose(ended -> {
            IOException reason = new IOException("Connection closed");
            ready.completeExceptionally(reason);
            stored.completeExceptionally(reason);
        });
        connection.send(login);
        ready.get(5, TimeUnit.SECONDS);
        connection.send(reading);
        return stored.get(5, TimeUnit.SECONDS);
    } finally {
        connection.close();
    }
}
