package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.examples.docs.tls.SecureCollector;
import de.splatgames.aether.connex.examples.docs.tls.SecureStation;
import de.splatgames.aether.connex.examples.docs.tls.ServerKey;
import de.splatgames.aether.connex.examples.docs.tls.TestCertificates;
import de.splatgames.aether.connex.examples.docs.tls.TrustedAuthorities;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class LoadBalancerTest {

    private static final byte[] LOGIN =
            HexFormat.of().parseHex("13" + "00" + "0a6e6f7274682d70696572" + "06736563726574");
    private static final Login KNOWN = new Login("north-pier", "secret");
    private static final String LINE = "PROXY TCP4 192.0.2.7 192.0.2.1 50000 4100\r\n";

    private final ConnexChannel connex = ConnexChannel.forProtocol(StationProtocol.create(),
            PacketDirection.TO_ACCEPTOR, StationProtocol.MAX_FRAME_LENGTH);
    private final BlockingQueue<Throwable> failures = new LinkedBlockingQueue<>();
    private final BlockingQueue<InetAddress> addresses = new LinkedBlockingQueue<>();

    @Test
    void aHealthCheckThatOnlyConnectsLeavesNoFailure() throws Exception {
        final BlockingQueue<Object> closed = new LinkedBlockingQueue<>();
        try (OwnServer server = new OwnServer(channel -> this.connex.install(channel, (phase, connection) -> {
            connection.onClose(closed::add);
            return new Collector(connection, login -> true, reading -> { });
        }), this.failures::add)) {
            connect(server).close();
            assertThat(closed.poll(5, TimeUnit.SECONDS)).isNotNull();
            assertThat(this.failures).isEmpty();
        }
    }

    @Test
    void aProxyHeaderIsReadAsAFrameAndRefused() throws Exception {
        try (OwnServer server = new OwnServer(channel -> this.connex.install(channel,
                (phase, connection) -> new Collector(connection, login -> true, reading -> { })),
                this.failures::add)) {
            // The line, a login, and enough behind it to fill the 80 bytes that the letter P announces.
            assertThat(answerTo(server, bytes(LINE, LOGIN, LOGIN, LOGIN))).isEqualTo(-1);
            assertThat(code()).isEqualTo(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE);
            // The binary form of the header.
            assertThat(answerTo(server, HexFormat.of().parseHex(
                    "0d0a0d0a000d0a515549540a" + "2111000cc0000207c0000201c3501b58"))).isEqualTo(-1);
            assertThat(code()).isEqualTo(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE);
        }
    }

    @Test
    void theHandlerReadsTheLineAndTheLoginBehindIt() throws Exception {
        try (Doorkeeper door = door(Duration.ofMinutes(1)); OwnServer server = behindABalancer(door)) {
            for (final boolean inPieces : new boolean[] {false, true}) {
                try (Socket balancer = connect(server)) {
                    balancer.setSoTimeout(5_000);
                    final byte[] start = bytes(LINE, LOGIN);
                    for (int sent = 0; sent < start.length; sent += inPieces ? 1 : start.length) {
                        balancer.getOutputStream().write(start, sent, inPieces ? 1 : start.length);
                    }
                    assertThat(balancer.getInputStream().readNBytes(3)).isEqualTo(new byte[] {2, 0, 60});
                    assertThat(this.addresses.poll(5, TimeUnit.SECONDS))
                            .isEqualTo(InetAddress.ofLiteral("192.0.2.7"));
                }
            }
            assertThat(this.failures).isEmpty();
        }
    }

    @Test
    void aRefusalBehindTheLineIsReported() throws Exception {
        try (Doorkeeper door = door(Duration.ofMinutes(1)); OwnServer server = behindABalancer(door)) {
            assertThat(answerTo(server, bytes(LINE, new byte[] {1, 9}))).isEqualTo(-1);
            assertThat(code()).isEqualTo(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE);
        }
    }

    @Test
    void aSecondLineDoesNotChangeTheAddress() throws Exception {
        try (Doorkeeper door = door(Duration.ofMinutes(1)); OwnServer server = behindABalancer(door)) {
            final String forged = LINE.replace("192.0.2.7", "192.0.2.9");
            assertThat(answerTo(server, bytes(LINE + forged + forged))).isEqualTo(-1);
            assertThat(code()).isEqualTo(Diagnostics.PACKET_NOT_REGISTERED_IN_PHASE);
            assertThat(this.addresses).containsExactly(InetAddress.ofLiteral("192.0.2.7"));
        }
    }

    @Test
    void theHandlerClosesWithoutAnAddress() throws Exception {
        try (Doorkeeper door = door(Duration.ofMinutes(1)); OwnServer server = behindABalancer(door)) {
            for (final String start : new String[] {
                "GET / HTTP/1.1\r\n",
                "x".repeat(107),
                "PROXY TCP4 localhost 192.0.2.1 50000 4100\r\n",
                "PROXY TCP4 300.1.1.1 192.0.2.1 50000 4100\r\n",
                "PROXY UNKNOWN 192.0.2.7 192.0.2.1 50000 4100\r\n",
                "PROXY UNKNOWN\r\n",
                "\r\n\r\n\0\r\nQUIT\n"}) {
                assertThat(answerTo(server, bytes(start))).as(start).isEqualTo(-1);
            }
            assertThat(this.addresses).isEmpty();
        }
    }

    @Test
    void aConnectionWithoutALineIsClosed() throws Exception {
        try (Doorkeeper door = door(Duration.ofMillis(200)); OwnServer server = behindABalancer(door)) {
            assertThat(answerTo(server, bytes(""))).as("silent").isEqualTo(-1);
            assertThat(answerTo(server, bytes("PROXY TCP4 192"))).as("half a line").isEqualTo(-1);
            assertThat(answerTo(server, bytes(LINE))).as("no login").isEqualTo(-1);
        }
    }

    @Test
    void theStationsAreCountedByTheirOwnAddress() throws Exception {
        final Doorkeeper one = new Doorkeeper(new ConnectionLimits(10, 1), Duration.ofMinutes(1),
                Set.of(StationProtocol.REPORTING), this::collector);
        try (one; OwnServer server = behindABalancer(one); Socket first = connect(server);
             Socket second = connect(server); Socket other = connect(server)) {
            first.setSoTimeout(5_000);
            first.getOutputStream().write(bytes(LINE, LOGIN));
            assertThat(first.getInputStream().readNBytes(3)).isEqualTo(new byte[] {2, 0, 60});
            second.setSoTimeout(5_000);
            second.getOutputStream().write(bytes(LINE));
            assertThat(second.getInputStream().read()).as("the same address").isEqualTo(-1);
            other.setSoTimeout(5_000);
            other.getOutputStream().write(bytes(LINE.replace("192.0.2.7", "192.0.2.8"), LOGIN));
            assertThat(other.getInputStream().readNBytes(3)).isEqualTo(new byte[] {2, 0, 60});
        }
    }

    @Test
    void aStationLogsInOverTlsBehindTheLine() throws Exception {
        final BlockingQueue<String> reports = new LinkedBlockingQueue<>();
        final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final CompletableFuture<ReadingStored> stored = new CompletableFuture<>();
        final Doorkeeper door = new Doorkeeper(new ConnectionLimits(10, 10), Duration.ofMinutes(1),
                Set.of(StationProtocol.REPORTING), (phase, connection) -> {
                    this.addresses.add(connection.attributes().get(ConnectionLimits.STATION_ADDRESS));
                    return new Collector(connection, KNOWN::equals, readings::add);
                });
        final CryptoStage serverTls = ServerKey.read(TestCertificates.file("server.p12"), "server",
                TestCertificates.PASSWORD).tls();
        final CryptoStage clientTls = TrustedAuthorities.in(TestCertificates.file("trust.p12"),
                TestCertificates.PASSWORD);
        try (door; SecureCollector collector = new SecureCollector(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                new BalancedChannel(serverTls, door, reports::add));
             Balancer balancer = new Balancer(
                     new InetSocketAddress(InetAddress.getLoopbackAddress(), collector.port()), LINE);
             SecureStation station = new SecureStation(clientTls)) {
            final Connection connection = station.connect("localhost", balancer.port(),
                    (phase, established) -> new Station(established, ready, stored::complete), reports::add);
            connection.send(KNOWN);
            assertThat(ready.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
            connection.send(new Reading(1, -125));
            assertThat(readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125));
            assertThat(stored.get(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(1));
            assertThat(this.addresses.poll(5, TimeUnit.SECONDS)).isEqualTo(InetAddress.ofLiteral("192.0.2.7"));
            assertThat(reports).isEmpty();
            connection.close();
        }
    }

    @Test
    void aSilentConnectionIsClosedBeforeTheHandshake() throws Exception {
        final CryptoStage serverTls = ServerKey.read(TestCertificates.file("server.p12"), "server",
                TestCertificates.PASSWORD).tls();
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        final Doorkeeper door = new Doorkeeper(new ConnectionLimits(10, 10), Duration.ofMillis(200),
                Set.of(StationProtocol.REPORTING), (phase, connection) -> {
                    connection.onClose(closed::complete);
                    return collector(phase, connection);
                });
        try (door; SecureCollector collector = new SecureCollector(
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
                new BalancedChannel(serverTls, door, report -> { }));
             Socket silent = new Socket(InetAddress.getLoopbackAddress(), collector.port())) {
            silent.getOutputStream().write(bytes(LINE));
            // Netty itself would close it after ten seconds.
            assertThat(closed.get(5, TimeUnit.SECONDS).phase()).isEqualTo(StationProtocol.LOGIN);
        }
    }

    private Doorkeeper door(final Duration loginTime) {
        return new Doorkeeper(new ConnectionLimits(10, 10), loginTime, Set.of(StationProtocol.REPORTING),
                this::collector);
    }

    /** The first phase that is asked for notes the address, once for each connection. */
    private Collector collector(final PhaseId phase, final Connection connection) {
        if (phase.equals(StationProtocol.LOGIN)) {
            this.addresses.add(connection.attributes().get(ConnectionLimits.STATION_ADDRESS));
        }
        return new Collector(connection, KNOWN::equals, reading -> { });
    }

    private OwnServer behindABalancer(final Doorkeeper door) throws InterruptedException {
        return new OwnServer(channel -> channel.pipeline().addLast(new ProxyLine(door, (accepted, station) -> {
            this.connex.install(accepted, (phase, connection) -> {
                connection.attributes().set(ConnectionLimits.STATION_ADDRESS, station);
                return door.listenerFor(phase, connection);
            });
            accepted.pipeline().addLast(OwnServer.reporting(this.failures::add));
        })), beforeTheProtocol -> { });
    }

    private Object code() throws InterruptedException {
        return this.failures.poll(5, TimeUnit.SECONDS) instanceof final ProtocolViolationException refused
                ? refused.code() : null;
    }

    private static int answerTo(final OwnServer server, final byte[] bytes) throws Exception {
        try (Socket peer = connect(server)) {
            peer.setSoTimeout(5_000);
            peer.getOutputStream().write(bytes);
            return peer.getInputStream().read();
        }
    }

    private static Socket connect(final OwnServer server) throws Exception {
        return new Socket(server.address().getAddress(), server.address().getPort());
    }

    private static byte[] bytes(final String line, final byte[]... frames) {
        final ByteArrayOutputStream all = new ByteArrayOutputStream();
        all.writeBytes(line.getBytes(StandardCharsets.US_ASCII));
        for (final byte[] frame : frames) {
            all.writeBytes(frame);
        }
        return all.toByteArray();
    }
}
