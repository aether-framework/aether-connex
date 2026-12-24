package de.splatgames.aether.connex.examples.docs.reference;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** The client program of the station example. */
// @start region="station-example-station-program"
public final class StationProgram {

    public static void main(String[] args) throws Exception {
        System.out.println(report(new InetSocketAddress("localhost", 4100),
                new Reading(1, -125)));
    }

    static ReadingStored report(InetSocketAddress collector, Reading reading)
            throws Exception {
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        CompletableFuture<ReadingStored> stored = new CompletableFuture<>();
        Connection connection = Connex.client(StationProtocol.create(),
                collector, StationProtocol.MAX_FRAME_LENGTH,
                (phase, own) -> new Station(own, ready, stored::complete));
        try {
            connection.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            connection.send(reading);
            return stored.get(5, TimeUnit.SECONDS);
        } finally {
            connection.close();
        }
    }
}
// @end
