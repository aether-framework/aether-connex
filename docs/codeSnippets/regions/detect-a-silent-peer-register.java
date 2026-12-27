.register(StationProtocol.LOGIN,
        PacketDirection.TO_ACCEPTOR, 9, StillHere.class,
        StillHereListener.class, StillHere.CODEC)
.register(StationProtocol.LOGIN,
        PacketDirection.TO_INITIATOR, 9, StillHere.class,
        StillHereListener.class, StillHere.CODEC)
.register(StationProtocol.REPORTING,
        PacketDirection.TO_ACCEPTOR, 9, StillHere.class,
        StillHereListener.class, StillHere.CODEC)
.register(StationProtocol.REPORTING,
        PacketDirection.TO_INITIATOR, 9, StillHere.class,
        StillHereListener.class, StillHere.CODEC)
