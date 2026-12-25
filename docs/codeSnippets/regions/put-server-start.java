public ExposedCollector(InetSocketAddress address, Duration loginTime,
                        Predicate<Login> known, Consumer<Reading> store)
        throws IOException {
    this.door = new Doorkeeper(new ConnectionLimits(5_000, 20), loginTime,
            Set.of(StationProtocol.REPORTING),
            (phase, connection) -> new Collector(connection, known, store));
    this.server = Connex.server(StationProtocol.create(), address,
            StationProtocol.MAX_FRAME_LENGTH, this.door);
}

@Override
public void close() {
    this.server.close();
    this.door.close();
}
