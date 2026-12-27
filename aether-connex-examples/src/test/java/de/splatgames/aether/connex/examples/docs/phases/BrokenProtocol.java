package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;

/** A table with three mistakes. */
public final class BrokenProtocol {

    private BrokenProtocol() {
    }

    // @start region="build-the-protocol-table-mistakes"
    public static Protocol create() {
        PhaseId login = PhaseId.of("login");
        PhaseId reporting = PhaseId.of("reporting");
        PhaseId service = PhaseId.of("service");
        return new PacketRegistry()
                .declarePhase(login)
                .declareTransition(login, reporting)
                .declarePhase(reporting)
                .declarePhase(service)
                .declareInitialPhase(login)
                .register(login, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(reporting, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(login, PacketDirection.TO_ACCEPTOR, 0,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .build();
    }
    // @end
}
