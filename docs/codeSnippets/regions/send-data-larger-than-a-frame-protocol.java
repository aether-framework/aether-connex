public static Protocol create() {
    return new PacketRegistry()
            .declarePhase(REPORTING)
            .declareInitialPhase(REPORTING)
            .register(REPORTING, PacketDirection.TO_ACCEPTOR, 3,
                    PhotoPart.class, PhotoListener.class, PhotoPart.CODEC)
            .register(REPORTING, PacketDirection.TO_INITIATOR, 3,
                    PartStored.class, PhotoAnswerListener.class,
                    PartStored.CODEC)
            .build();
}
