public final class WindProtocol {

    public static final PhaseId REPORTING = PhaseId.of("reporting");
    public static final int MAX_FRAME_LENGTH = 1024;

    private WindProtocol() {
    }

    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(REPORTING)
                .declareInitialPhase(REPORTING)
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, 2,
                        WindReading.class, WindListener.class,
                        WindReading.CODEC)
                .build();
    }
}
