registry.register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                LoginAccepted.class, LoginAnswerListener.class,
                LoginAccepted.CODEC)
        .register(REPORTING, PacketDirection.TO_INITIATOR, 0,
                LoginAccepted.class, LoginAnswerListener.class,
                LoginAccepted.CODEC);
