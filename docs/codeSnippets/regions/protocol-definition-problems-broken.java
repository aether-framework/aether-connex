static Protocol create() {
    return new PacketRegistry()
            .declarePhase(PhaseId.of("reporting"))
            .register(PhaseId.of("reporting"), ReadingCodec.direction(), 1,
                    Reading.class, ReportingListener.class,
                    ReadingCodec.codec())
            .register(PhaseId.of("reporting"), StationStatusCodec.direction(), 1,
                    StationStatus.class, ReportingListener.class,
                    StationStatusCodec.codec())
            .register(PhaseId.of("report"), ReadingBatchCodec.direction(), 3,
                    ReadingBatch.class, ReportingListener.class,
                    ReadingBatchCodec.codec())
            .build();
}
