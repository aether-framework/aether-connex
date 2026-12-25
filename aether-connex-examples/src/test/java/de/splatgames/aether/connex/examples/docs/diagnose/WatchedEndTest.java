package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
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
import org.junit.jupiter.api.Test;

import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class WatchedEndTest {

    @Test
    void aStationThatForgetsToMoveClosesItsOwnConnection() throws Exception {
        assertThat(conversation(false, true)).isEqualTo(Output.of("station-stays.txt"));
    }

    @Test
    void aCollectorThatForgetsToMoveClosesOnTheReading() throws Exception {
        assertThat(conversation(true, false)).isEqualTo(Output.of("collector-stays.txt"));
    }

    private static String conversation(final boolean stationMoves, final boolean collectorMoves)
            throws Exception {
        final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
        final CompletableFuture<Void> ready = new CompletableFuture<>();
        final CompletableFuture<String> station = new CompletableFuture<>();
        final CompletableFuture<String> collector = new CompletableFuture<>();
        final Protocol protocol = StationProtocol.create();
        final ListenerFactory collectors = (phase, connection) ->
                new CollectorEnd(connection, collectorMoves, readings);
        final ListenerFactory stations = (phase, connection) -> new StationEnd(connection, stationMoves, ready);
        try (Connex.Server server = Connex.server(protocol, Output.ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                WatchedEnd.watched("collector", collectors, collector::complete))) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH, WatchedEnd.watched("station", stations, station::complete));
            connection.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            connection.send(new Reading(1, -125));
            final String output = station.get(5, TimeUnit.SECONDS) + "\n" + collector.get(5, TimeUnit.SECONDS) + "\n";
            assertThat(readings).isEmpty();
            return output;
        }
    }

    private record CollectorEnd(Connection connection, boolean moves, BlockingQueue<Reading> readings)
            implements LoginListener, ReadingListener {

        @Override
        public void onLogin(final Login login) {
            this.connection.send(new LoginAccepted(60));
            if (this.moves) {
                this.connection.enterPhase(StationProtocol.REPORTING);
            }
        }

        @Override
        public void onReading(final Reading reading) {
            this.readings.add(reading);
        }
    }

    private record StationEnd(Connection connection, boolean moves, CompletableFuture<Void> ready)
            implements LoginAnswerListener, ReadingAnswerListener {

        @Override
        public void onLoginAccepted(final LoginAccepted answer) {
            if (this.moves) {
                this.connection.enterPhase(StationProtocol.REPORTING);
            }
            this.ready.complete(null);
        }

        @Override
        public void onReadingStored(final ReadingStored answer) {
            throw new AssertionError("No reading is stored in this conversation.");
        }
    }
}
