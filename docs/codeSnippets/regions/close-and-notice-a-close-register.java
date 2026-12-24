.register(StationProtocol.LOGIN,
        PacketDirection.TO_INITIATOR, 1, LoginRefused.class,
        LoginRefusedListener.class, LoginRefused.CODEC)
