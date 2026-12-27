public final class OffloadedProtocol {

    private OffloadedProtocol() {
    }

    public static Protocol create(DispatchMode listeners) {
        PhaseAttributes attributes = PhaseAttributes.defaults()
                .withDispatchMode(listeners);
        return new PacketRegistry()
                .declarePhase(StationProtocol.LOGIN, attributes)
                .declarePhase(StationProtocol.REPORTING, attributes)
                .declareInitialPhase(StationProtocol.LOGIN)
                .declareTransition(StationProtocol.LOGIN,
                        StationProtocol.REPORTING)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class,
                        ReadingStored.CODEC)
                .build();
    }
}
