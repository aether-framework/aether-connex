package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** The program of a station that sends one reading, in the version that both ends know. */
final class VersionedReport {

    private VersionedReport() {
    }

    // @start region="agree-version-start"
    static ReadingStored send(InetSocketAddress collector, Login login,
                              Reading reading) throws Exception {
        CompletableFuture<Integer> ready = new CompletableFuture<>();
        CompletableFuture<ReadingStored> stored = new CompletableFuture<>();
        Connection station = Connex.client(VersionedProtocol.create(),
                collector, VersionedProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new VersionedStation(
                        connection, login, ready, stored::complete));
        try {
            station.send(new Hello(VersionedProtocol.NEWEST));
            ready.get(10, TimeUnit.SECONDS);
            station.send(reading);
            return stored.get(10, TimeUnit.SECONDS);
        } finally {
            station.close();
        }
    }
    // @end
}
