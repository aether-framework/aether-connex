package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;

/** The protocol of version 1 with a phase that ignores packets which only a newer collector knows. */
public final class ToleratingProtocol {

    public static final PhaseId REPORTING = PhaseId.of("reporting");

    private ToleratingProtocol() {
    }

    public static PacketRegistry registry() {
        PacketRegistry registry = new PacketRegistry();
        // @start region="change-protocol-drop"
        registry.declarePhase(REPORTING, PhaseAttributes.defaults()
                .withPolicy(UnexpectedPacketPolicy.drop()));
        // @end
        return registry.declareInitialPhase(REPORTING);
    }
}
