private static final PhaseId LOGIN = StationProtocol.LOGIN;
private static final PhaseId REPORTING = StationProtocol.REPORTING;

private static PacketRegistry phases() {
    PhaseAttributes encrypted = PhaseAttributes.defaults()
            .withSecurityLevel(SecurityLevel.ENCRYPTED);
    return new PacketRegistry()
            .declarePhase(LOGIN, encrypted)
            .declarePhase(REPORTING, encrypted)
            .declareInitialPhase(LOGIN)
            .declareTransition(LOGIN, REPORTING);
}
