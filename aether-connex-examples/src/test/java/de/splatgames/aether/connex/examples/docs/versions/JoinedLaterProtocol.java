package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;

import static de.splatgames.aether.connex.api.protocol.PacketDirection.TO_ACCEPTOR;
import static de.splatgames.aether.connex.api.protocol.PacketDirection.TO_INITIATOR;

/** A protocol whose first version had no version packet: the newer one adds it to the first phase. */
public final class JoinedLaterProtocol {

    public static final PhaseId LOGIN = PhaseId.of("login");
    public static final PhaseId LOGIN_2 = PhaseId.of("login-2");
    public static final PhaseId REPORTING_1 = PhaseId.of("reporting-1");
    public static final PhaseId REPORTING_2 = PhaseId.of("reporting-2");

    private JoinedLaterProtocol() {
    }

    public static Protocol create() {
        PacketRegistry registry = new PacketRegistry();
        // @start region="agree-version-added-later"
        registry.declarePhase(LOGIN)
                .declarePhase(LOGIN_2)
                .declarePhase(REPORTING_1)
                .declarePhase(REPORTING_2)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, REPORTING_1)
                .declareTransition(LOGIN, LOGIN_2)
                .declareTransition(LOGIN_2, REPORTING_2)
                // Stations of version 1 start with their login, as ever.
                .register(LOGIN, TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                // Newer stations start with this packet instead.
                .register(LOGIN, TO_ACCEPTOR, 1,
                        Hello.class, HelloListener.class, Hello.CODEC)
                .register(LOGIN, TO_INITIATOR, 1,
                        Welcome.class, WelcomeListener.class, Welcome.CODEC);
        // @end
        return registry.register(LOGIN, TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class, LoginAccepted.CODEC)
                .register(LOGIN_2, TO_ACCEPTOR, 0, Login.class, LoginListener.class, Login.CODEC)
                .register(LOGIN_2, TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class, LoginAccepted.CODEC)
                .register(REPORTING_1, TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, new ReadingOfVersion1())
                .register(REPORTING_1, TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class, new ReadingStoredOfVersion1())
                .register(REPORTING_2, TO_ACCEPTOR, 1, Reading.class, ReadingListener.class, Reading.CODEC)
                .register(REPORTING_2, TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class, ReadingStored.CODEC)
                .build();
    }
}
