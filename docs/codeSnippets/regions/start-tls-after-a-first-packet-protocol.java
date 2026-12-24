public static Protocol create() {
    PhaseAttributes encrypted = PhaseAttributes.defaults()
            .withSecurityLevel(SecurityLevel.ENCRYPTED);
    return new PacketRegistry()
            .declarePhase(GREETING)
            .declarePhase(CONFIRMING, encrypted)
            .declarePhase(LOGIN, encrypted)
            .declareInitialPhase(GREETING)
            .declareTransition(GREETING, CONFIRMING)
            .declareTransition(CONFIRMING, LOGIN)
            .register(GREETING, PacketDirection.TO_ACCEPTOR, 0,
                    StartTls.class, StartTlsListener.class, StartTls.CODEC)
            .register(GREETING, PacketDirection.TO_INITIATOR, 0,
                    TlsReady.class, TlsReadyListener.class, TlsReady.CODEC)
            .register(CONFIRMING, PacketDirection.TO_ACCEPTOR, 0,
                    Confirmation.class, ConfirmationListener.class,
                    Confirmation.CODEC)
            .register(CONFIRMING, PacketDirection.TO_INITIATOR, 0,
                    Confirmation.class, ConfirmationListener.class,
                    Confirmation.CODEC)
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                    Login.class, LoginListener.class, Login.CODEC)
            .register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                    LoginAccepted.class, LoginAnswerListener.class,
                    LoginAccepted.CODEC)
            .build();
}
