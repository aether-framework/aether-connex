registry.declarePhase(SERVICE)
        .declareTransition(reporting, SERVICE)
        .register(reporting, PacketDirection.TO_INITIATOR, 2,
                StartService.class, StartServiceListener.class,
                StartService.CODEC)
        .register(reporting, PacketDirection.TO_ACCEPTOR, 2,
                ServiceReady.class, ServiceReadyListener.class,
                ServiceReady.CODEC)
        .register(reporting, PacketDirection.TO_INITIATOR, 1,
                ReadingStored.class, ReadingAnswerListener.class,
                ReadingStored.CODEC)
        .register(SERVICE, PacketDirection.TO_INITIATOR, 1,
                ReadingStored.class, ReadingAnswerListener.class,
                ReadingStored.CODEC);
