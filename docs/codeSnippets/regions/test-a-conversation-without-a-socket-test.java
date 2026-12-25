class StationLoginTest extends EmbeddedProtocolTest {

    private final List<Reading> stored = new CopyOnWriteArrayList<>();
    private final CompletableFuture<LoginAccepted> ready =
            new CompletableFuture<>();

    @Test
    void aReadingIsStoredAfterTheLogin() {
        connect(StationProtocol.create(),
                (phase, connection) -> new Collector(connection,
                        login -> login.token().equals("secret"),
                        this.stored::add),
                (phase, connection) -> new Station(connection,
                        this.ready, answer -> { }),
                StationProtocol.MAX_FRAME_LENGTH);

        initiatorSide().send(new Login("north-pier", "secret"));
        awaitUntil(this.ready::isDone);
        awaitUntil(() -> acceptorSide().phase()
                .equals(StationProtocol.REPORTING));
        assertEquals(StationProtocol.REPORTING, initiatorSide().phase());

        initiatorSide().send(new Reading(1, -125));
        awaitUntil(() -> this.stored.size() == 1);
        assertEquals(new Reading(1, -125), this.stored.getFirst());
    }
}
