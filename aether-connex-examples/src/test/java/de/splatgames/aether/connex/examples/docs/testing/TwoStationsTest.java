package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class TwoStationsTest {

    // @start region="test-over-a-real-connection-two-stations"
    private final Protocol protocol = StationProtocol.create();
    private final BlockingQueue<String> names = new LinkedBlockingQueue<>();

    @Test
    void theCollectorServesASecondStation() throws Exception {
        InetSocketAddress anyPort = new InetSocketAddress(
                InetAddress.getLoopbackAddress(), 0);
        try (Connex.Server server = Connex.server(this.protocol, anyPort,
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Collector(connection,
                        login -> this.names.add(login.station()),
                        reading -> { }))) {
            logIn(server, "north-pier");
            assertEquals("north-pier", this.names.poll(5, TimeUnit.SECONDS));
            logIn(server, "south-pier");
            assertEquals("south-pier", this.names.poll(5, TimeUnit.SECONDS));
        }
    }

    private void logIn(Connex.Server server, String name) throws Exception {
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        Connection connection = Connex.client(this.protocol,
                server.localAddress(), StationProtocol.MAX_FRAME_LENGTH,
                (phase, opened) -> new Station(opened, ready, stored -> { }));
        try {
            connection.send(new Login(name, "secret"));
            ready.get(5, TimeUnit.SECONDS);
        } finally {
            connection.close();
        }
    }
    // @end
}
