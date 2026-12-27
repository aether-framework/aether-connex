PacketRegistry registry = new PacketRegistry()
        .declarePhase(HELLO)
        .declarePhase(LOGIN)
        .declarePhase(REPORTING_1)
        .declarePhase(REPORTING_2)
        .declareInitialPhase(HELLO)
        .declareTransition(HELLO, LOGIN)
        .declareTransition(LOGIN, REPORTING_1)
        .declareTransition(LOGIN, REPORTING_2)
        .register(HELLO, TO_ACCEPTOR, 0,
                Hello.class, HelloListener.class, Hello.CODEC)
        .register(HELLO, TO_INITIATOR, 0,
                Welcome.class, WelcomeListener.class, Welcome.CODEC);
