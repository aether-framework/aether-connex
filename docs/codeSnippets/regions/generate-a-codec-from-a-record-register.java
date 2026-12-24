public static Protocol create() {
    PhaseId reporting = StationStatusCodec.phase();
    return new PacketRegistry()
            .declarePhase(reporting)
            .declareInitialPhase(reporting)
            .register(reporting, StationStatusCodec.direction(), 2,
                    StationStatus.class, ReportingListener.class,
                    StationStatusCodec.codec())
            .build();
}
