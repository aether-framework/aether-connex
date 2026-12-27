@Test
void aWindReadingArrives() throws Exception {
    BlockingQueue<WindReading> arrived = new LinkedBlockingQueue<>();
    var protocol = WindProtocol.create();
    var anyPort = new InetSocketAddress(
            InetAddress.getLoopbackAddress(), 0);
    WindListener collector = arrived::add;
    WindListener station = packet -> { };
    try (var server = Connex.server(protocol, anyPort,
            WindProtocol.MAX_FRAME_LENGTH, (phase, opened) -> collector)) {
        Connection connection = Connex.client(protocol,
                server.localAddress(), WindProtocol.MAX_FRAME_LENGTH,
                (phase, opened) -> station);
        try {
            connection.send(new WindReading(7, 125, "mast"));
            assertThat(arrived.poll(5, TimeUnit.SECONDS))
                    .isEqualTo(new WindReading(7, 125, "mast"));
        } finally {
            connection.close();
        }
    }
}
