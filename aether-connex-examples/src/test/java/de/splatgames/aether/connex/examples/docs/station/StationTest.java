package de.splatgames.aether.connex.examples.docs.station;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class StationTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    @Test
    void aKnownStationLogsInAndItsReadingIsStored() throws Exception {
        final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
        final BlockingQueue<ReadingStored> answers = new LinkedBlockingQueue<>();
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Collector(connection, StationTest::isKnown, readings::add))) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, established) -> new Station(established, ready, answers::add));
            try {
                connection.send(new Login("north-pier", "secret"));
                assertThat(ready.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
                connection.send(new Reading(1, -125));
                assertThat(readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125));
                assertThat(answers.poll(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(1));
            } finally {
                connection.close();
            }
        }
    }

    @Test
    void anUnknownStationIsDisconnected() throws Exception {
        final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Collector(connection, StationTest::isKnown, readings::add))) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, established) -> new Station(established, ready, answer -> { }));
            connection.onClose(closed::complete);
            connection.send(new Login("north-pier", "guessed"));
            assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(connection);
            assertThat(ready).isNotDone();
        }
    }

    private static boolean isKnown(final Login login) {
        return login.equals(new Login("north-pier", "secret"));
    }
}
