public static Connection logIn(Protocol protocol,
                               InetSocketAddress address,
                               Consumer<ReadingStored> stored)
        throws Exception {
    CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
    Connection connection = Connex.client(protocol, address,
            StationProtocol.MAX_FRAME_LENGTH,
            (phase, c) -> new OffloadedStation(ready, stored));
    try {
        connection.send(new Login("north-pier", "secret"));
        connection.enterPhase(StationProtocol.REPORTING);
        ready.get(5, TimeUnit.SECONDS);
        return connection;
    } catch (Exception noAnswer) {
        connection.close();
        throw noAnswer;
    }
}
