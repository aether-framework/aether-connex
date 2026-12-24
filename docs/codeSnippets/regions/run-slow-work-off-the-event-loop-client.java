public record OffloadedStation(Connection connection,
                               CompletableFuture<LoginAccepted> ready,
                               Consumer<ReadingStored> stored)
        implements LoginAnswerListener, ReadingAnswerListener {

    public static Connection logIn(InetSocketAddress address,
                                   Consumer<ReadingStored> stored)
            throws Exception {
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        Connection connection = Connex.client(
                OffloadedProtocol.create(DispatchMode.EVENT_LOOP),
                address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, c) -> new OffloadedStation(c, ready, stored));
        try {
            connection.onClose(ended -> ready.completeExceptionally(
                    new IOException("Connection closed")));
            connection.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            return connection;
        } catch (Exception noAnswer) {
            connection.close();
            throw noAnswer;
        }
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.ready.complete(answer);
    }

    @Override
    public void onReadingStored(ReadingStored answer) {
        this.stored.accept(answer);
    }
}
