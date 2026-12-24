.register(StationProtocol.REPORTING,
        PacketDirection.TO_INITIATOR, 2, NewInterval.class,
        NewIntervalListener.class, NewInterval.CODEC)
