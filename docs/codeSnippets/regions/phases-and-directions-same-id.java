registry.register(login, PacketDirection.TO_ACCEPTOR, 0,
                Login.class, LoginListener.class, Login.CODEC)
        .register(reporting, PacketDirection.TO_ACCEPTOR, 0,
                Reading.class, ReadingListener.class, Reading.CODEC);
