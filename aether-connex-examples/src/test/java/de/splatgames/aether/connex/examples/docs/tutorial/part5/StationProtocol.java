package de.splatgames.aether.connex.examples.docs.tutorial.part5;

// @start region="tutorial-5-station-protocol"
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;

public final class StationProtocol {

    public static final PhaseId LOGIN = PhaseId.of("login");
    public static final PhaseId REPORTING = PhaseId.of("reporting");
    public static final int MAX_FRAME_LENGTH = 1024;

    private StationProtocol() {
    }

    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(LOGIN)
                .declarePhase(REPORTING, PhaseAttributes.defaults()
                        .withDispatchMode(DispatchMode.ORDERED_OFFLOAD))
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
                .register(ReportCodec.phase(), ReportCodec.direction(), 2,
                        Report.class, ReadingListener.class,
                        ReportCodec.codec())
                .build();
    }
}
// @end
