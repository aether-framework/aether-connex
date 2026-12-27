package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.protocol.PacketContext;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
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

import java.util.concurrent.atomic.LongAdder;

/** The table of the station with a chosen policy for the phase {@code login}. */
public final class LoginPolicies {

    private LoginPolicies() {
    }

    // @start region="packets-that-do-not-belong-count"
    /** Counts packets that arrive too early, and keeps the last one. */
    public static final class EarlyPackets
            implements UnexpectedPacketPolicy.Callback {

        private final LongAdder count = new LongAdder();
        private volatile PacketContext last;

        @Override
        public void onUnexpectedPacket(PacketContext context) {
            this.count.increment();
            this.last = context;
        }

        public String report() {
            return this.count.sum() + " refused, last: " + this.last;
        }
    }
    // @end

    /**
     * Returns the table.
     *
     * @param policy what happens to an unexpected packet during the login
     * @return the protocol of the station
     */
    public static Protocol create(final UnexpectedPacketPolicy policy) {
        final PacketRegistry registry = new PacketRegistry();
        // @start region="packets-that-do-not-belong-policy"
        registry.declarePhase(StationProtocol.LOGIN,
                PhaseAttributes.defaults().withPolicy(policy));
        // @end
        return registry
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
                .build();
    }
}
