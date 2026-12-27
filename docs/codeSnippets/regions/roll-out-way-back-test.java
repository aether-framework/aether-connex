@Test
void anUpdatedStationLogsInAtTheOldCollector() throws Exception {
    CompletableFuture<Integer> ready = new CompletableFuture<>();
    try (Connex.Server old = Connex.server(VersionOne.protocol(), anyPort(),
            1024, (phase, connection) -> new VersionOne.Collector(
                    connection, reading -> { }))) {
        Connection station = connect(VersionedProtocol.create(), old,
                (phase, connection) -> new VersionedStation(
                        connection, LOGIN, ready, answer -> { }));
        station.send(new Hello(2));
        assertThat(ready.get(5, TimeUnit.SECONDS)).isEqualTo(1);
        station.close();
    }
}
