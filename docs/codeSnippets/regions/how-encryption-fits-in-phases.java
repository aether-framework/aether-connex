private static final PhaseId LOGIN = StationProtocol.LOGIN;
private static final PhaseId REPORTING = StationProtocol.REPORTING;

private static PacketRegistry phases(SecurityLevel level) {
    PhaseAttributes attributes = PhaseAttributes.defaults()
            .withSecurityLevel(level);
    return new PacketRegistry()
            .declarePhase(LOGIN, attributes)
            .declarePhase(REPORTING, attributes)
            .declareInitialPhase(LOGIN)
            .declareTransition(LOGIN, REPORTING);
}
