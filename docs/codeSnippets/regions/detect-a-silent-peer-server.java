Connex.Server server = Connex.server(StillHereProtocol.create(),
        address, StationProtocol.MAX_FRAME_LENGTH,
        (phase, connection) -> {
            if (phase.equals(StationProtocol.LOGIN)) {
                heartbeat.watch(connection);
            }
            return new WatchedCollector(connection, heartbeat);
        });
