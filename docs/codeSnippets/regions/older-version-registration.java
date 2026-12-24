registry.register(REPORTING_2, TO_ACCEPTOR, 1,
                Reading.class, ReadingListener.class, Reading.CODEC)
        .register(REPORTING_2, TO_INITIATOR, 1,
                ReadingStored.class, ReadingAnswerListener.class,
                ReadingStored.CODEC)
        .register(REPORTING_1, TO_ACCEPTOR, 1,
                Reading.class, ReadingListener.class,
                new ReadingOfVersion1())
        .register(REPORTING_1, TO_INITIATOR, 1,
                ReadingStored.class, ReadingAnswerListener.class,
                new ReadingStoredOfVersion1());
