package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;

/** The table with one generated codec, for both ends. */
public final class StatusProtocol {

    private StatusProtocol() {
    }

    // @start region="generate-a-codec-from-a-record-register"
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
    // @end
}
