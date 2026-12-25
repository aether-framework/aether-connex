Connection connection = Connex.client(StillHereProtocol.create(),
        address, StationProtocol.MAX_FRAME_LENGTH, (phase, self) ->
                new WatchedStation(self, heartbeat));
heartbeat.watch(connection);
