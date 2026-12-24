public final class CollectorServer implements AutoCloseable {

    private final Set<Connection> open = ConcurrentHashMap.newKeySet();
    private final Connex.Server server;

    public CollectorServer(InetSocketAddress address,
                           Predicate<Login> known,
                           Consumer<Reading> store) throws IOException {
        this.server = Connex.server(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH, (phase, connection) -> {
                    if (this.open.add(connection)) {
                        connection.onClose(this.open::remove);
                    }
                    return new Collector(connection, known, store);
                });
    }

    public InetSocketAddress address() {
        return this.server.localAddress();
    }
