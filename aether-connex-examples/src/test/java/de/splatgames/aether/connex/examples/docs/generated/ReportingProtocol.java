package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;

/** The packets with generated codecs, in one phase. */
public final class ReportingProtocol {

    static final int MAX_FRAME_LENGTH = 1024;

    private ReportingProtocol() {
    }

    // @start region="generate-a-codec-from-a-record-register"
    public static Protocol create() {
        PhaseId reporting = PhaseId.of("reporting");
        return new PacketRegistry()
                .declarePhase(reporting)
                .declareInitialPhase(reporting)
                .register(ReadingCodec.phase(), ReadingCodec.direction(), 1,
                        Reading.class, ReportingListener.class,
                        ReadingCodec.codec())
                .register(StationStatusCodec.phase(),
                        StationStatusCodec.direction(), 2,
                        StationStatus.class, ReportingListener.class,
                        StationStatusCodec.codec())
                .register(ReadingBatchCodec.phase(),
                        ReadingBatchCodec.direction(), 3,
                        ReadingBatch.class, ReportingListener.class,
                        ReadingBatchCodec.codec())
                .build();
    }
    // @end
}
