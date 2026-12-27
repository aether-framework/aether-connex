package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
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

/** The table of the station with a sign of life in both phases and directions. */
public final class StillHereProtocol {

    private StillHereProtocol() {
    }

    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(StationProtocol.LOGIN)
                .declarePhase(StationProtocol.REPORTING)
                .declareInitialPhase(StationProtocol.LOGIN)
                .declareTransition(StationProtocol.LOGIN, StationProtocol.REPORTING)
                .register(StationProtocol.LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(StationProtocol.LOGIN, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class, LoginAccepted.CODEC)
                .register(StationProtocol.REPORTING, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(StationProtocol.REPORTING, PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class, ReadingStored.CODEC)
                // @start region="detect-a-silent-peer-register"
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_ACCEPTOR, 9, StillHere.class,
                        StillHereListener.class, StillHere.CODEC)
                .register(StationProtocol.LOGIN,
                        PacketDirection.TO_INITIATOR, 9, StillHere.class,
                        StillHereListener.class, StillHere.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_ACCEPTOR, 9, StillHere.class,
                        StillHereListener.class, StillHere.CODEC)
                .register(StationProtocol.REPORTING,
                        PacketDirection.TO_INITIATOR, 9, StillHere.class,
                        StillHereListener.class, StillHere.CODEC)
                // @end
                .build();
    }
}
