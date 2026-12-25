package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TwoStationsTest {

    // @start region="test-over-a-real-connection-two-stations"
    private final Protocol protocol = StationProtocol.create();
    private final BlockingQueue<Reading> stored = new LinkedBlockingQueue<>();
    private final List<Connection> stations = new ArrayList<>();

    @Test
    void theCollectorServesTwoStationsAtOnce() throws Exception {
        InetSocketAddress anyPort = new InetSocketAddress(
                InetAddress.getLoopbackAddress(), 0);
        try (Connex.Server server = Connex.server(this.protocol, anyPort,
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Collector(connection,
                        login -> login.token().equals("secret"),
                        this.stored::add))) {
            Connection north = logIn(server, "north-pier");
            Connection south = logIn(server, "south-pier");

            north.send(new Reading(1, -125));
            assertEquals(new Reading(1, -125),
                    this.stored.poll(5, TimeUnit.SECONDS));
            south.send(new Reading(2, 80));
            assertEquals(new Reading(2, 80),
                    this.stored.poll(5, TimeUnit.SECONDS));
        }
    }

    private Connection logIn(Connex.Server server, String name)
            throws Exception {
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        Connection station = Connex.client(this.protocol,
                server.localAddress(), StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Station(connection, ready,
                        answer -> { }));
        this.stations.add(station);
        station.send(new Login(name, "secret"));
        ready.get(5, TimeUnit.SECONDS);
        return station;
    }

    @AfterEach
    void closeTheStations() {
        this.stations.forEach(Connection::close);
    }
    // @end
}
