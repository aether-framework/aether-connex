package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

/** The table of the station, in which each end chooses where its own listeners run. */
// @start region="run-slow-work-off-the-event-loop-protocol"
public final class OffloadedProtocol {

    private OffloadedProtocol() {
    }

    public static Protocol create(DispatchMode listeners) {
        PhaseAttributes attributes = PhaseAttributes.defaults()
                .withDispatchMode(listeners);
        return new PacketRegistry()
                .declarePhase(StationProtocol.LOGIN, attributes)
                .declarePhase(StationProtocol.REPORTING, attributes)
                .declareInitialPhase(StationProtocol.LOGIN)
                .declareTransition(StationProtocol.LOGIN,
                        StationProtocol.REPORTING)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class,
                        ReadingStored.CODEC)
                .build();
    }
}
// @end
