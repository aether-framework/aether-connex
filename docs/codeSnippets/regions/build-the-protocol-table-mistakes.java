public static Protocol create() {
    PhaseId login = PhaseId.of("login");
    PhaseId reporting = PhaseId.of("reporting");
    PhaseId service = PhaseId.of("service");
    return new PacketRegistry()
            .declarePhase(login)
            .declareTransition(login, reporting)
            .declarePhase(reporting)
            .declarePhase(service)
            .declareInitialPhase(login)
            .register(login, PacketDirection.TO_ACCEPTOR, 0,
                    Login.class, LoginListener.class, Login.CODEC)
            .register(reporting, PacketDirection.TO_ACCEPTOR, 1,
                    Reading.class, ReadingListener.class, Reading.CODEC)
            .register(login, PacketDirection.TO_ACCEPTOR, 0,
                    Reading.class, ReadingListener.class, Reading.CODEC)
            .build();
}
