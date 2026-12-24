package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

/** The station with a third phase, which the collector starts while readings are under way. */
public final class ServiceProtocol {

    public static final PhaseId SERVICE = PhaseId.of("service");

    private ServiceProtocol() {
    }

    /**
     * Returns the table.
     *
     * @return the protocol; it starts in {@code reporting} to keep the sample short
     */
    public static Protocol create() {
        final PhaseId reporting = StationProtocol.REPORTING;
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(reporting)
                .declareInitialPhase(reporting)
                .register(reporting, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC);
        // @start region="split-a-protocol-into-phases-table"
        registry.declarePhase(SERVICE)
                .declareTransition(reporting, SERVICE)
                .register(reporting, PacketDirection.TO_INITIATOR, 2,
                        StartService.class, StartServiceListener.class,
                        StartService.CODEC)
                .register(reporting, PacketDirection.TO_ACCEPTOR, 2,
                        ServiceReady.class, ServiceReadyListener.class,
                        ServiceReady.CODEC)
                .register(reporting, PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class,
                        ReadingStored.CODEC)
                .register(SERVICE, PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class,
                        ReadingStored.CODEC);
        // @end
        return registry.build();
    }
}
