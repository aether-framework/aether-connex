package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

/**
 * The table of a peer that does not follow the order: it knows the ids of the collector and has them all in one phase.
 *
 * <p>A station with the table of {@link StationProtocol} cannot do this. Its own end refuses to send.
 */
public final class EarlyStation {

    private EarlyStation() {
    }

    /**
     * Returns the table.
     *
     * @return a protocol that lets its client send a reading before the login
     */
    public static Protocol create() {
        return new PacketRegistry()
                .declarePhase(StationProtocol.LOGIN)
                .declareInitialPhase(StationProtocol.LOGIN)
                .register(StationProtocol.LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(StationProtocol.LOGIN, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(StationProtocol.LOGIN, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class, LoginAccepted.CODEC)
                .build();
    }
}
