package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.phases.EarlyStation;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.examples.docs.versions.StationVersions;
import de.splatgames.aether.connex.examples.docs.versions.VersionedCollector;
import de.splatgames.aether.connex.examples.docs.versions.VersionedProtocol;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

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
                    stations.add(logIn(collector.address()));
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
                    return new Collector(connection, LOGIN::equals,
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

    @Test
    void aPeerThatDoesNotLogInIsClosedInEveryPhase() throws Exception {
        final byte[] hello = HexFormat.of().parseHex("02" + "00" + "02");
        final byte[] welcome = {2, 0, 2};
        try (Doorkeeper door = new Doorkeeper(new ConnectionLimits(10, 10), Duration.ofMillis(200),
                Set.of(VersionedProtocol.REPORTING_1, VersionedProtocol.REPORTING_2),
                (phase, connection) -> new VersionedCollector(connection, LOGIN::equals, new StationVersions(),
                        reading -> { }));
             Connex.Server server = Connex.server(VersionedProtocol.create(), loopback(),
                     VersionedProtocol.MAX_FRAME_LENGTH, door)) {
            try (Socket silent = connect(server.localAddress())) {
                assertThat(silent.getInputStream().read()).as("silent in hello").isEqualTo(-1);
            }
            try (Socket stopped = connect(server.localAddress())) {
                stopped.getOutputStream().write(hello);
                assertThat(stopped.getInputStream().readNBytes(3)).isEqualTo(welcome);
                assertThat(stopped.getInputStream().read()).as("silent in login").isEqualTo(-1);
            }
        }
    }

    @Test
    void aFactoryThatFailsDoesNotUseUpAPlace() throws Exception {
        final AtomicBoolean databaseIsDown = new AtomicBoolean(true);
        try (Doorkeeper door = new Doorkeeper(new ConnectionLimits(1, 1), Duration.ofMinutes(1),
                Set.of(StationProtocol.REPORTING), (phase, connection) -> {
                    if (phase.equals(StationProtocol.REPORTING) && databaseIsDown.getAndSet(false)) {
                        throw new IllegalStateException("The database does not answer");
                    }
                    return new Collector(connection, LOGIN::equals, this.readings::add);
                });
             Connex.Server server = Connex.server(StationProtocol.create(), loopback(),
                     StationProtocol.MAX_FRAME_LENGTH, door)) {
            try (Socket failed = connect(server.localAddress())) {
                assertThat(failed.getInputStream().read()).isEqualTo(-1);
            }
            logIn(server.localAddress()).close();
        }
    }

    @Test
    void anIpv6NetworkCountsAsOne() throws Exception {
        final ConnectionLimits limits = new ConnectionLimits(100, 2);
        final Connection first = new CountedConnection("2001:db8:0:1::1");
        assertThat(limits.admit(first)).isTrue();
        assertThat(limits.admit(new CountedConnection("2001:db8:0:1:ffff::2"))).isTrue();
        assertThat(limits.admit(new CountedConnection("2001:db8:0:1::3"))).isFalse();
        assertThat(limits.admit(new CountedConnection("2001:db8:0:2::1"))).isTrue();
        assertThat(limits.admit(new CountedConnection("192.0.2.7"))).isTrue();
        limits.release(first);
        limits.release(first);
        assertThat(limits.admit(new CountedConnection("2001:db8:0:1::3"))).isTrue();
        assertThat(limits.admit(new CountedConnection("2001:db8:0:1::4"))).isFalse();
    }

    @Test
    void anIpv4AddressWrittenAsIpv6IsTheSameAddress() {
        final ConnectionLimits limits = new ConnectionLimits(100, 1);
        assertThat(limits.admit(new CountedConnection("::ffff:192.0.2.7"))).isTrue();
        assertThat(limits.admit(new CountedConnection("192.0.2.7"))).isFalse();
        assertThat(limits.admit(new CountedConnection("::ffff:192.0.2.8"))).isTrue();
    }

    /** Returns once the collector has accepted the login, so the connection is counted. */
    private static Connection logIn(final InetSocketAddress collector) throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final Connection station = Connex.client(StationProtocol.create(), collector,
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Station(connection, ready, stored -> { }));
        station.send(LOGIN);
        ready.get(5, TimeUnit.SECONDS);
        return station;
    }

    private ExposedCollector collector(final Duration loginTime) throws Exception {
        return new ExposedCollector(loopback(), loginTime, LOGIN::equals, this.readings::add);
    }

    private static Socket connect(final ExposedCollector collector) throws Exception {
        return connect(collector.address());
    }

    /** A read on it waits at most five seconds. */
    private static Socket connect(final InetSocketAddress server) throws Exception {
        final Socket socket = new Socket(server.getAddress(), server.getPort());
        socket.setSoTimeout(5_000);
        return socket;
    }

    private static InetSocketAddress loopback() {
        return new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    }
}
