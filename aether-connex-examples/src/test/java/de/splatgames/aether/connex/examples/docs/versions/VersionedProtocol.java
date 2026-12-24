package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;

import static de.splatgames.aether.connex.api.protocol.PacketDirection.TO_ACCEPTOR;
import static de.splatgames.aether.connex.api.protocol.PacketDirection.TO_INITIATOR;

/** The protocol in version 2, which still has the phase of version 1. Both ends use it. */
public final class VersionedProtocol {

    // @start region="agree-version-names"
    public static final int OLDEST = 1;
    public static final int NEWEST = 2;
    public static final int MAX_FRAME_LENGTH = 1024;

    public static final PhaseId HELLO = PhaseId.of("hello");
    public static final PhaseId LOGIN = PhaseId.of("login");
    public static final PhaseId REPORTING_1 = PhaseId.of("reporting-1");
    public static final PhaseId REPORTING_2 = PhaseId.of("reporting-2");

    /** What both ends agreed on, kept for the phases after the first. */
    public static final ConnectionAttributes.Key<Integer> VERSION =
            ConnectionAttributes.Key.of("version", Integer.class);

    public static PhaseId reportingPhase(int version) {
        return version == 1 ? REPORTING_1 : REPORTING_2;
    }
    // @end

    private VersionedProtocol() {
    }

    public static Protocol create() {
        // @start region="agree-version-protocol"
        PacketRegistry registry = new PacketRegistry()
                .declarePhase(HELLO)
                .declarePhase(LOGIN)
                .declarePhase(REPORTING_1)
                .declarePhase(REPORTING_2)
                .declareInitialPhase(HELLO)
                .declareTransition(HELLO, LOGIN)
                .declareTransition(LOGIN, REPORTING_1)
                .declareTransition(LOGIN, REPORTING_2)
                .register(HELLO, TO_ACCEPTOR, 0,
                        Hello.class, HelloListener.class, Hello.CODEC)
                .register(HELLO, TO_INITIATOR, 0,
                        Welcome.class, WelcomeListener.class, Welcome.CODEC);
        // @end
        registry.register(LOGIN, TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(LOGIN, TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC);
        // @start region="older-version-registration"
        registry.register(REPORTING_2, TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(REPORTING_2, TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class,
                        ReadingStored.CODEC)
                .register(REPORTING_1, TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class,
                        new ReadingOfVersion1())
                .register(REPORTING_1, TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class,
                        new ReadingStoredOfVersion1());
        // @end
        return registry.build();
    }
}
