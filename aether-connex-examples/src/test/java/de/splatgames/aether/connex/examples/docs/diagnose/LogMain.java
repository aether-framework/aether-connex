package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.UnexpectedPacketPolicy;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.net.Socket;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** A program of its own, so that its log starts empty: a dropped packet, then a listener that waits. */
public final class LogMain {

    static final List<String> TRACED = List.of(
            "de.splatgames.aether.connex.core.internal.RejectionReporter",
            "de.splatgames.aether.connex.core.internal.BlockedLoopDetector");

    private LogMain() {
    }

    public static void main(final String[] arguments) throws Exception {
        final CountDownLatch handled = new CountDownLatch(1);
        try (Connex.Server server = Connex.server(dropping(), Output.ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new SlowCollector(connection, handled));
             Socket station = new Socket(server.localAddress().getAddress(), server.localAddress().getPort())) {
            // Two frames: a reading with id 1 that comes too early, then a login with id 0.
            station.getOutputStream().write(new byte[] {3, 1, 2, 4});
            station.getOutputStream().write(new byte[] {5, 0, 1, 'a', 1, 'b'});
            if (!handled.await(20, TimeUnit.SECONDS)) {
                throw new IllegalStateException("The login did not arrive.");
            }
        }
    }

    private static Protocol dropping() {
        final PhaseAttributes drops = PhaseAttributes.defaults().withPolicy(UnexpectedPacketPolicy.drop());
        return new PacketRegistry()
                .declarePhase(StationProtocol.LOGIN, drops)
                .declarePhase(StationProtocol.REPORTING)
                .declareInitialPhase(StationProtocol.LOGIN)
                .declareTransition(StationProtocol.LOGIN, StationProtocol.REPORTING)
                .register(StationProtocol.LOGIN, PacketDirection.TO_ACCEPTOR, 0,
                        Login.class, LoginListener.class, Login.CODEC)
                .register(StationProtocol.REPORTING, PacketDirection.TO_ACCEPTOR, 1,
                        Reading.class, ReadingListener.class, Reading.CODEC)
                .build();
    }

    private record SlowCollector(Connection connection, CountDownLatch handled)
            implements LoginListener, ReadingListener {

        @Override
        public void onLogin(final Login login) {
            try {
                // Stands for a slow database: this wait is the mistake that the log is to show.
                TimeUnit.SECONDS.sleep(4);
            } catch (final InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
            this.handled.countDown();
        }

        @Override
        public void onReading(final Reading reading) {
            throw new AssertionError("A reading before the login reached the listener.");
        }
    }
}
