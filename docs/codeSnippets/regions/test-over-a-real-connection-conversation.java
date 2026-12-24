interface StationConversation {

    void connect(Protocol protocol, ListenerFactory acceptor,
                 ListenerFactory initiator, int maxFrameLength);

    Connection acceptorSide();
    Connection initiatorSide();

    void awaitUntil(BooleanSupplier condition);

    @Test
    default void aReadingIsStoredAfterTheLogin() {
        List<Reading> stored = new CopyOnWriteArrayList<>();
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        connect(StationProtocol.create(),
                (phase, connection) -> new Collector(connection,
                        login -> login.token().equals("secret"), stored::add),
                (phase, connection) -> new Station(connection, ready,
                        answer -> { }),
                StationProtocol.MAX_FRAME_LENGTH);

        initiatorSide().send(new Login("north-pier", "secret"));
        awaitUntil(ready::isDone);
        awaitUntil(() -> acceptorSide().phase()
                .equals(StationProtocol.REPORTING));
        initiatorSide().send(new Reading(1, -125));
        awaitUntil(() -> stored.size() == 1);
        assertEquals(new Reading(1, -125), stored.getFirst());
    }
}
