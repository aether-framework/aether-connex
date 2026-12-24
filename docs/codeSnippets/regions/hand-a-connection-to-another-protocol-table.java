static Protocol loginOnly() {
    return new PacketRegistry()
            .declarePhase(StationProtocol.LOGIN)
            .declareInitialPhase(StationProtocol.LOGIN)
            .register(StationProtocol.LOGIN,
                    PacketDirection.TO_ACCEPTOR, 0,
                    Login.class, LoginListener.class, Login.CODEC)
            .register(StationProtocol.LOGIN,
                    PacketDirection.TO_INITIATOR, 0,
                    LoginAccepted.class, LoginAnswerListener.class,
                    LoginAccepted.CODEC)
            .build();
}
