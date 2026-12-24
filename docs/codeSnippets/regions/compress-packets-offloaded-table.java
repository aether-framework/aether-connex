static Protocol protocol() {
    return new PacketRegistry()
            .declarePhase(LOGIN, PhaseAttributes.defaults()
                    .withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
            .declarePhase(REPORTS)
            .declareInitialPhase(LOGIN)
            .declareTransition(LOGIN, REPORTS)
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                    Login.class, LoginListener.class, Login.CODEC)
            .register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                    LoginAccepted.class, LoginAnswerListener.class,
                    LoginAccepted.CODEC)
            .register(REPORTS, PacketDirection.TO_INITIATOR, 0,
                    LoginAccepted.class, LoginAnswerListener.class,
                    LoginAccepted.CODEC)
            .register(REPORTS, PacketDirection.TO_ACCEPTOR, 0,
                    Report.class, ReportListener.class, Report.CODEC)
            .register(REPORTS, PacketDirection.TO_INITIATOR, 1,
                    ReportStored.class, ReportAnswerListener.class,
                    ReportStored.CODEC)
            .build();
}
