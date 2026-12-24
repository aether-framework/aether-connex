public static Protocol create() {
    PhaseId reporting = PhaseId.of("reporting");
    return new PacketRegistry()
            .declarePhase(reporting)
            .declareInitialPhase(reporting)
            .register(ReadingCodec.phase(), ReadingCodec.direction(), 1,
                    Reading.class, ReportingListener.class,
                    ReadingCodec.codec())
            .register(StationStatusCodec.phase(),
                    StationStatusCodec.direction(), 2,
                    StationStatus.class, ReportingListener.class,
                    StationStatusCodec.codec())
            .register(ReadingBatchCodec.phase(),
                    ReadingBatchCodec.direction(), 3,
                    ReadingBatch.class, ReportingListener.class,
                    ReadingBatchCodec.codec())
            .build();
}
