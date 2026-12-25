registry.declarePhase(LOGIN)
        .declarePhase(LOGIN_2)
        .declarePhase(REPORTING_1)
        .declarePhase(REPORTING_2)
        .declareInitialPhase(LOGIN)
        .declareTransition(LOGIN, REPORTING_1)
        .declareTransition(LOGIN, LOGIN_2)
        .declareTransition(LOGIN_2, REPORTING_2)
        // Stations of version 1 start with their login, as ever.
        .register(LOGIN, TO_ACCEPTOR, 0,
                Login.class, LoginListener.class, Login.CODEC)
        // Newer stations start with this packet instead.
        .register(LOGIN, TO_ACCEPTOR, 1,
                Hello.class, HelloListener.class, Hello.CODEC)
        .register(LOGIN, TO_INITIATOR, 1,
                Welcome.class, WelcomeListener.class, Welcome.CODEC);
