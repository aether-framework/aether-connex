private static PacketRegistry phases() {
    PhaseAttributes encrypted = PhaseAttributes.defaults()
            .withSecurityLevel(SecurityLevel.ENCRYPTED);
    return new PacketRegistry()
            .declarePhase(GREETING)
            .declarePhase(CONFIRMING, encrypted)
            .declarePhase(LOGIN, encrypted)
            .declareInitialPhase(GREETING)
            .declareTransition(GREETING, CONFIRMING)
            .declareTransition(CONFIRMING, LOGIN);
}
