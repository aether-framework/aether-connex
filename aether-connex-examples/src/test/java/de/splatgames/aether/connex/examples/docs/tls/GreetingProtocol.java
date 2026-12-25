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

import static de.splatgames.aether.connex.examples.docs.station.StationProtocol.LOGIN;

/** A protocol whose first phase is in the clear, and whose other phases are encrypted. */
public final class GreetingProtocol {

    public static final PhaseId GREETING = PhaseId.of("greeting");
    public static final PhaseId CONFIRMING = PhaseId.of("confirming");

    private GreetingProtocol() {
    }

    // @start region="start-tls-after-a-first-packet-phases"
    private static PacketRegistry phases() {
        PhaseAttributes encrypted = PhaseAttributes.defaults()
                .withSecurityLevel(SecurityLevel.ENCRYPTED);
        return new PacketRegistry()
                .declarePhase(GREETING)
                .declarePhase(CONFIRMING, encrypted)
                .declarePhase(LOGIN, encrypted)
                .declareInitialPhase(GREETING)
                .declareTransition(GREETING, CONFIRMING)
                .declareTransition(CONFIRMING, LOGIN);
    }
    // @end

    public static Protocol create() {
        return phases()
                .register(GREETING, PacketDirection.TO_ACCEPTOR, 0,
                        StartTls.class, StartTlsListener.class, StartTls.CODEC)
                .register(GREETING, PacketDirection.TO_INITIATOR, 0,
                        TlsReady.class, TlsReadyListener.class, TlsReady.CODEC)
                .register(CONFIRMING, PacketDirection.TO_ACCEPTOR, 0,
                        Confirmation.class, ConfirmationListener.class,
                        Confirmation.CODEC)
                .register(CONFIRMING, PacketDirection.TO_INITIATOR, 0,
                        Confirmation.class, ConfirmationListener.class,
                        Confirmation.CODEC)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .build();
    }
}
