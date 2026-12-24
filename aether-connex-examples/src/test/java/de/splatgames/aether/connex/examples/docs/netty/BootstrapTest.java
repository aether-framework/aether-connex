package de.splatgames.aether.connex.examples.docs.netty;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(value = 60, threadMode = Timeout.ThreadMode.SEPARATE_THREAD)
class BootstrapTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    @Test
    void theOwnServerAndTheOwnClientTalkToEachOther() throws Exception {
        final BlockingQueue<ReadingStored> answers = new LinkedBlockingQueue<>();
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (CollectorServer server = new CollectorServer(ANY_PORT,
                (phase, connection) -> new Collector(connection, login -> true, reading -> { }));
             StationClient client = new StationClient()) {
            final Connection station = client.connect(server.localAddress(),
                    (phase, connection) -> new Station(connection, ready, answers::add));
            station.onClose(closed::complete);
            station.send(new Login("north-pier", "secret"));
            assertThat(ready.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
            station.send(new Reading(1, -125));
            assertThat(answers.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(1));
        }
        assertThat(closed.get(5, TimeUnit.SECONDS)).isNotNull();
    }

    @Test
    void theOwnServerAcceptsAClientOfConnex() throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        try (CollectorServer server = new CollectorServer(ANY_PORT,
                (phase, connection) -> new Collector(connection, login -> true, reading -> { }))) {
            final Connection station = Connex.client(StationProtocol.create(), server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, connection) -> new Station(connection, ready, answer -> { }));
            station.send(new Login("north-pier", "secret"));
            assertThat(ready.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
            station.close();
        }
    }
}
