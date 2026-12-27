package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;

/** A definition with three mistakes. */
final class BrokenProtocol {

    private BrokenProtocol() {
    }

    // @start region="protocol-definition-problems-broken"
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
    // @end
}
