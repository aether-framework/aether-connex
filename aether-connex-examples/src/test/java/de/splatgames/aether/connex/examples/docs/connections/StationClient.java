package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Connects to a collector, reports one reading, and closes. */
public final class StationClient {

    private StationClient() {
    }

    // @start region="connect-a-client-report"
    public static ReadingStored report(InetSocketAddress collector,
                                       Login login, Reading reading)
            throws Exception {
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        CompletableFuture<ReadingStored> stored = new CompletableFuture<>();

        Connection connection = Connex.client(StationProtocol.create(),
                collector, StationProtocol.MAX_FRAME_LENGTH,
                (phase, self) -> new Station(self, ready, stored::complete));
        try {
            connection.onClose(ended -> {
                IOException reason = new IOException("Connection closed");
                ready.completeExceptionally(reason);
                stored.completeExceptionally(reason);
            });
            connection.send(login);
            ready.get(5, TimeUnit.SECONDS);
            connection.send(reading);
            return stored.get(5, TimeUnit.SECONDS);
        } finally {
            connection.close();
        }
    }
    // @end
}
