public final class OffloadedServer {

    private OffloadedServer() {
    }

    public static Connex.Server start(InetSocketAddress address,
                                      StationDatabase database)
            throws IOException {
        return Connex.server(
                OffloadedProtocol.create(DispatchMode.ORDERED_OFFLOAD),
                address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) ->
                        new DatabaseCollector(connection, database));
    }
}
