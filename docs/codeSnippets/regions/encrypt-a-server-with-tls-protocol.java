public static Protocol create(SecurityLevel level) {
    return phases(level)
            .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                    Login.class, LoginListener.class, Login.CODEC)
            .register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                    LoginAccepted.class, LoginAnswerListener.class,
                    LoginAccepted.CODEC)
            .register(REPORTING, PacketDirection.TO_ACCEPTOR, 1,
                    Reading.class, ReadingListener.class, Reading.CODEC)
            .register(REPORTING, PacketDirection.TO_INITIATOR, 1,
                    ReadingStored.class, ReadingAnswerListener.class,
                    ReadingStored.CODEC)
            .build();
}
