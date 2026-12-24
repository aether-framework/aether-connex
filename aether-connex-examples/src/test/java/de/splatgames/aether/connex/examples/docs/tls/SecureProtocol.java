package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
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

/** The protocol of the station, in which no phase works without encryption. */
public final class SecureProtocol {

    // @start region="how-encryption-fits-in-phases"
    private static final PhaseId LOGIN = StationProtocol.LOGIN;
    private static final PhaseId REPORTING = StationProtocol.REPORTING;

    private static PacketRegistry phases() {
        PhaseAttributes encrypted = PhaseAttributes.defaults()
                .withSecurityLevel(SecurityLevel.ENCRYPTED);
        return new PacketRegistry()
                .declarePhase(LOGIN, encrypted)
                .declarePhase(REPORTING, encrypted)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, REPORTING);
    }
    // @end

    // @start region="encrypt-a-server-with-tls-protocol"
    public static Protocol create() {
        return phases()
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

    private SecureProtocol() {
    }
}
