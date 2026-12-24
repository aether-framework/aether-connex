package de.splatgames.aether.connex.examples.docs.tutorial.part1;

// @start region="tutorial-1-station-protocol"
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;

public final class StationProtocol {

    public static final PhaseId REPORTING = PhaseId.of("reporting");
    public static final int MAX_FRAME_LENGTH = 1024;

    private StationProtocol() {
    }

    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(REPORTING)
                .declareInitialPhase(REPORTING)
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(REPORTING, PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class,
                        ReadingStored.CODEC)
                .build();
    }
}
// @end
