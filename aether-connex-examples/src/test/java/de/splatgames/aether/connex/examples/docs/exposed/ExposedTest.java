package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.phases.EarlyStation;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class ExposedTest {

    private static final Login LOGIN = new Login("north-pier", "secret");

    private final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();

    // @start region="put-server-test-silent"
    @Test
    void aSilentConnectionIsClosed() throws Exception {
        try (ExposedCollector collector = collector(Duration.ofMillis(200));
             Socket silent = connect(collector)) {
            silent.setSoTimeout(5_000);
            assertThat(silent.getInputStream().read()).isEqualTo(-1);
        }
    }
    // @end

    @Test
    void theTwentyFirstConnectionOfOneAddressIsClosed() throws Exception {
        try (ExposedCollector collector = collector(Duration.ofMinutes(1))) {
            List<Connection> stations = new ArrayList<>();
            try {
                for (int i = 0; i < 20; i++) {
                    stations.add(logIn(collector));
                }
                try (Socket next = connect(collector)) {
                    next.setSoTimeout(5_000);
                    assertThat(next.getInputStream().read()).isEqualTo(-1);
                }
            } finally {
                stations.forEach(Connection::close);
            }
        }
    }

    @Test
    void aClosedConnectionMakesRoomForAnother() throws Exception {
        final ConnectionLimits limits = new ConnectionLimits(1, 1);
        final BlockingQueue<Boolean> admitted = new LinkedBlockingQueue<>();
        final BlockingQueue<Connection> ended = new LinkedBlockingQueue<>();
        final Protocol protocol = StationProtocol.create();
        try (Connex.Server server = Connex.server(protocol, loopback(), StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> {
                    if (phase.equals(StationProtocol.LOGIN)) {
                        admitted.add(limits.admit(connection));
                        connection.onClose(ended::add);
                    }
                    return new de.splatgames.aether.connex.examples.docs.station.Collector(connection, LOGIN::equals,
                            this.readings::add);
                })) {
            final Socket first = new Socket(InetAddress.getLoopbackAddress(), server.localAddress().getPort());
            assertThat(admitted.poll(5, TimeUnit.SECONDS)).isTrue();
            first.close();
            assertThat(ended.poll(5, TimeUnit.SECONDS)).isNotNull();
            try (Socket second = new Socket(InetAddress.getLoopbackAddress(), server.localAddress().getPort())) {
                assertThat(second.isConnected()).isTrue();
                assertThat(admitted.poll(5, TimeUnit.SECONDS)).isTrue();
            }
        }
    }

    @Test
    void aReadingBeforeTheLoginClosesTheConnection() throws Exception {
        try (ExposedCollector collector = collector(Duration.ofMinutes(1))) {
            final CompletableFuture<Connection> closed = new CompletableFuture<>();
            final Connection early = Connex.client(EarlyStation.create(), collector.address(),
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, connection) -> new Station(connection, new CompletableFuture<>(), stored -> { }));
            early.onClose(closed::complete);
            early.send(new Reading(1, -125));
            assertThat(closed.get(5, TimeUnit.SECONDS)).isSameAs(early);
            assertThat(this.readings).isEmpty();
        }
    }

    @Test
    void aStationThatLoggedInStaysAfterTheDeadline() throws Exception {
        final Duration loginTime = Duration.ofMillis(500);
        try (ExposedCollector collector = collector(loginTime)) {
            final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
            final CompletableFuture<Connection> closed = new CompletableFuture<>();
            final Connection station = Connex.client(StationProtocol.create(), collector.address(),
                    StationProtocol.MAX_FRAME_LENGTH,
                    (phase, connection) -> new Station(connection, ready, stored -> { }));
            try (Socket silent = connect(collector)) {
                station.onClose(closed::complete);
                station.send(LOGIN);
                ready.get(5, TimeUnit.SECONDS);
                silent.setSoTimeout(5_000);
                assertThat(silent.getInputStream().read()).as("the later deadline has passed").isEqualTo(-1);
                station.send(new Reading(1, -125));
                assertThat(this.readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125));
                assertThat(closed).isNotDone();
            } finally {
                station.close();
            }
        }
    }

    /** Returns once the collector has accepted the login, so the connection is counted. */
    private static Connection logIn(final ExposedCollector collector) throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final Connection station = Connex.client(StationProtocol.create(), collector.address(),
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Station(connection, ready, stored -> { }));
        station.send(LOGIN);
        ready.get(5, TimeUnit.SECONDS);
        return station;
    }

    private ExposedCollector collector(final Duration loginTime) throws Exception {
        return new ExposedCollector(loopback(), LOGIN::equals, this.readings::add, loginTime);
    }

    private static Socket connect(final ExposedCollector collector) throws Exception {
        return new Socket(collector.address().getAddress(), collector.address().getPort());
    }

    private static InetSocketAddress loopback() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    }
}
