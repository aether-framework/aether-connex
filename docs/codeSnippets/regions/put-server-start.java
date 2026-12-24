this.door = new Doorkeeper(new ConnectionLimits(5_000, 20), loginTime,
        (phase, connection) -> new Collector(connection, known, store));
this.server = Connex.server(StationProtocol.create(), address,
        StationProtocol.MAX_FRAME_LENGTH, this.door);
