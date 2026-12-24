registry.declarePhase(REPORTING, PhaseAttributes.defaults()
        .withPolicy(UnexpectedPacketPolicy.drop()));
