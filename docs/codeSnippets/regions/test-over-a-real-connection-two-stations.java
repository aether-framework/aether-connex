private final Protocol protocol = StationProtocol.create();
private final BlockingQueue<String> names = new LinkedBlockingQueue<>();

@Test
void theCollectorServesASecondStation() throws Exception {
    InetSocketAddress anyPort = new InetSocketAddress(
            InetAddress.getLoopbackAddress(), 0);
    try (Connex.Server server = Connex.server(this.protocol, anyPort,
            StationProtocol.MAX_FRAME_LENGTH,
            (phase, connection) -> new Collector(connection,
                    login -> this.names.add(login.station()),
                    reading -> { }))) {
        logIn(server, "north-pier");
        assertEquals("north-pier", this.names.poll(5, TimeUnit.SECONDS));
        logIn(server, "south-pier");
        assertEquals("south-pier", this.names.poll(5, TimeUnit.SECONDS));
    }
}

private void logIn(Connex.Server server, String name) throws Exception {
    CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
    Connection connection = Connex.client(this.protocol,
            server.localAddress(), StationProtocol.MAX_FRAME_LENGTH,
            (phase, opened) -> new Station(opened, ready, stored -> { }));
    try {
        connection.send(new Login(name, "secret"));
        ready.get(5, TimeUnit.SECONDS);
    } finally {
        connection.close();
    }
}
