package de.splatgames.aether.connex.examples.docs.station;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;

/** The protocol of the weather station and the collector, which both ends use. */
public final class StationProtocol {

    // @start region="station-phases"
    public static final PhaseId LOGIN = PhaseId.of("login");
    public static final PhaseId REPORTING = PhaseId.of("reporting");
    public static final int MAX_FRAME_LENGTH = 1024;
    // @end

    private StationProtocol() {
    }

    // @start region="station-protocol"
    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(REPORTING)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, REPORTING)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(REPORTING, PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class,
                        ReadingStored.CODEC)
                .build();
    }
    // @end
}
