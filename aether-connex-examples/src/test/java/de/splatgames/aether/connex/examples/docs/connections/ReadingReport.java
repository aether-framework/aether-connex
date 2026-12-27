package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Logs in and waits for the answers to two readings. */
final class ReadingReport {

    private ReadingReport() {
    }

    static List<ReadingStored> reportTwo(InetSocketAddress collector, Login login) throws Exception {
        // @start region="wait-for-an-answer-connect"
        PendingReadings pending = new PendingReadings(Duration.ofSeconds(5));
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        Connection connection = Connex.client(StationProtocol.create(),
                collector, StationProtocol.MAX_FRAME_LENGTH,
                (phase, self) -> new Station(self, ready, pending::answered));
        try {
            connection.onClose(ended -> {
                ready.completeExceptionally(new IOException("Not logged in"));
                pending.connectionClosed();
            });
            connection.send(login);
            ready.get(5, TimeUnit.SECONDS);

            var first = pending.report(connection, -125);
            var second = pending.report(connection, -118);
            return List.of(first.get(), second.get());
        } finally {
            connection.close();
        }
        // @end
    }
}
