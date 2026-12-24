package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

/** One id with two meanings, one in each phase. */
public final class SameId {

    private SameId() {
    }

    /**
     * Returns the table.
     *
     * @return the protocol
     */
    public static Protocol create() {
        final PhaseId login = StationProtocol.LOGIN;
        final PhaseId reporting = StationProtocol.REPORTING;
        final PacketRegistry registry = new PacketRegistry()
                .declarePhase(login)
                .declarePhase(reporting)
                .declareInitialPhase(login)
                .declareTransition(login, reporting);
        // @start region="phases-and-directions-same-id"
        registry.register(login, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(reporting, PacketDirection.TO_ACCEPTOR, 0,
                        Reading.class, ReadingListener.class, Reading.CODEC);
        // @end
        return registry
                .register(login, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class, LoginAccepted.CODEC)
                .build();
    }
}
