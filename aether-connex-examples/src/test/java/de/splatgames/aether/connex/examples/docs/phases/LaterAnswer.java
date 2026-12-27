package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.connection.Connection;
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

import static de.splatgames.aether.connex.examples.docs.station.StationProtocol.LOGIN;
import static de.splatgames.aether.connex.examples.docs.station.StationProtocol.REPORTING;

/** A login that is answered from a thread other than the event loop. */
public final class LaterAnswer {

    private LaterAnswer() {
    }

    // @start region="move-to-the-next-phase-later"
    /** Lets a station in, from any thread. */
    public static void accept(Connection connection) {
        connection.requestPhase(REPORTING);
        connection.send(new LoginAccepted(60));
    }
    // @end

    // @start region="move-to-the-next-phase-one-step"
    /** Lets a station in, from any thread, in one step. */
    public static void acceptInOneStep(Connection connection) {
        connection.sendAndRequestPhase(new LoginAccepted(60), REPORTING);
    }
    // @end

    /**
     * Returns the table for a login that a thread of the application answers.
     *
     * @return the protocol
     */
    public static Protocol create() {
        return withPackets(new PacketRegistry().declarePhase(LOGIN), true);
    }

    /**
     * Returns the table for a login that is answered in one step, with the answer in {@code login} only.
     *
     * @param offloaded whether the listener of {@code login} can wait
     * @return the protocol
     */
    public static Protocol createForOneStep(final boolean offloaded) {
        final PacketRegistry registry = new PacketRegistry();
        if (offloaded) {
            registry.declarePhase(LOGIN, PhaseAttributes.defaults().withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
        } else {
            registry.declarePhase(LOGIN);
        }
        return withPackets(registry, false);
    }

    /**
     * Returns the table for a login whose listener can wait.
     *
     * @return the protocol
     */
    public static Protocol createOffloaded() {
        final PacketRegistry registry = new PacketRegistry();
        // @start region="build-the-protocol-table-offload"
        registry.declarePhase(LOGIN, PhaseAttributes.defaults()
                .withDispatchMode(DispatchMode.ORDERED_OFFLOAD));
        // @end
        return withPackets(registry, true);
    }

    private static Protocol withPackets(final PacketRegistry registry, final boolean answerInBothPhases) {
        registry.declarePhase(REPORTING)
                .declareInitialPhase(LOGIN)
                .declareTransition(LOGIN, REPORTING)
                .register(LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(REPORTING, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .register(REPORTING, PacketDirection.TO_INITIATOR, 1,
                        ReadingStored.class, ReadingAnswerListener.class, ReadingStored.CODEC);
        if (!answerInBothPhases) {
            return registry.register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                    LoginAccepted.class, LoginAnswerListener.class, LoginAccepted.CODEC).build();
        }
        // @start region="move-to-the-next-phase-both-phases"
        registry.register(LOGIN, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC)
                .register(REPORTING, PacketDirection.TO_INITIATOR, 0,
                        LoginAccepted.class, LoginAnswerListener.class,
                        LoginAccepted.CODEC);
        // @end
        return registry.build();
    }
}
