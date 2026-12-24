private final Protocol protocol = StationProtocol.create();
private final BlockingQueue<Reading> stored = new LinkedBlockingQueue<>();
private final List<Connection> stations = new ArrayList<>();

@Test
void theCollectorServesTwoStationsAtOnce() throws Exception {
    InetSocketAddress anyPort = new InetSocketAddress(
            InetAddress.getLoopbackAddress(), 0);
    try (Connex.Server server = Connex.server(this.protocol, anyPort,
            StationProtocol.MAX_FRAME_LENGTH,
            (phase, connection) -> new Collector(connection,
                    login -> login.token().equals("secret"),
                    this.stored::add))) {
        Connection north = logIn(server, "north-pier");
        Connection south = logIn(server, "south-pier");

        north.send(new Reading(1, -125));
        assertEquals(new Reading(1, -125),
                this.stored.poll(5, TimeUnit.SECONDS));
        south.send(new Reading(2, 80));
        assertEquals(new Reading(2, 80),
                this.stored.poll(5, TimeUnit.SECONDS));
    }
}

private Connection logIn(Connex.Server server, String name)
        throws Exception {
    CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
    Connection station = Connex.client(this.protocol,
            server.localAddress(), StationProtocol.MAX_FRAME_LENGTH,
            (phase, connection) -> new Station(connection, ready,
                    answer -> { }));
    this.stations.add(station);
    station.send(new Login(name, "secret"));
    ready.get(5, TimeUnit.SECONDS);
    return station;
}

@AfterEach
void closeTheStations() {
    this.stations.forEach(Connection::close);
}
