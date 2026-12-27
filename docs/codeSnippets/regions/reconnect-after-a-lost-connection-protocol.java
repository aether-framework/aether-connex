public final class NumberedProtocol {

    private NumberedProtocol() {
    }

    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(StationProtocol.LOGIN)
                .declarePhase(StationProtocol.REPORTING)
                .declareInitialPhase(StationProtocol.LOGIN)
                .declareTransition(StationProtocol.LOGIN,
                        StationProtocol.REPORTING)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_ACCEPTOR, 0, Login.class,
                        LoginListener.class, Login.CODEC)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_INITIATOR, 0, LoginAccepted.class,
                        LoginAnswerListener.class, LoginAccepted.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_ACCEPTOR, 1, NumberedReading.class,
                        NumberedReadingListener.class, NumberedReading.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_INITIATOR, 1, NumberedAnswer.class,
                        NumberedAnswerListener.class, NumberedAnswer.CODEC)
                .build();
    }
}
