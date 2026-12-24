Connex.Server server = Connex.server(NumberedProtocol.create(),
        address, StationProtocol.MAX_FRAME_LENGTH,
        (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                ? new LoginSession(connection, known)
                : new NumberedSession(connection, store));
