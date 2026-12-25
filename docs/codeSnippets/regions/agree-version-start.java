static ReadingStored send(InetSocketAddress collector, Login login,
                          Reading reading) throws Exception {
    CompletableFuture<Integer> ready = new CompletableFuture<>();
    CompletableFuture<ReadingStored> stored = new CompletableFuture<>();
    Connection station = Connex.client(VersionedProtocol.create(),
            collector, VersionedProtocol.MAX_FRAME_LENGTH,
            (phase, connection) -> new VersionedStation(
                    connection, login, ready, stored::complete));
    try {
        station.send(new Hello(VersionedProtocol.NEWEST));
        ready.get(10, TimeUnit.SECONDS);
        station.send(reading);
        return stored.get(10, TimeUnit.SECONDS);
    } finally {
        station.close();
    }
}
