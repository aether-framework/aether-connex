@Test
void aStationWithoutACommonVersionLearnsWhy() throws Exception {
    CompletableFuture<Integer> ready = new CompletableFuture<>();
    try (Connex.Server server = collector()) {
        Connection station = connect(VersionedProtocol.create(), server,
                (phase, connection) -> new VersionedStation(
                        connection, LOGIN, ready, answer -> { }));
        station.send(new Hello(0));
        assertThatThrownBy(() -> ready.get(5, TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class)
                .hasMessageContaining("No common version");
    }
}
