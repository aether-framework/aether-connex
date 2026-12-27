package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;

import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Reports one reading over TLS. Arguments: the file with the authority, and the port of the collector. */
// @start region="connect-a-client-with-tls-program"
public final class SecureStationProgram {

    public static void main(String[] args) throws Exception {
        char[] password = System.getenv("STOREPASS").toCharArray();
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        CompletableFuture<ReadingStored> stored = new CompletableFuture<>();
        try (SecureStation station = new SecureStation(
                TrustedAuthorities.in(Path.of(args[0]), password))) {
            Connection connection = station.connect(
                    "localhost", Integer.parseInt(args[1]),
                    (phase, own) -> new Station(own, ready, stored::complete),
                    line -> System.out.println("Refused: " + line));
            connection.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            connection.send(new Reading(1, -125));
            System.out.println(stored.get(5, TimeUnit.SECONDS));
            connection.close();
        }
    }
}
// @end
