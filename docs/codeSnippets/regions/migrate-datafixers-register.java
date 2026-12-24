PacketRegistry registry = new PacketRegistry()
        .declarePhase(phase)
        .declareInitialPhase(phase)
        .register(phase, PacketDirection.TO_ACCEPTOR, 1,
                Reading.class, ReadingListener.class,
                OlderReadings.VERSION_1);
