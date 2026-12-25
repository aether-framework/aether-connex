package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BiFunction;
import javax.net.ssl.TrustManager;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(60)
class OwnCryptoStageTest {

    /** Longer than any test waits, so that only the short limit can end a connection. */
    private static final Duration LONG = Duration.ofSeconds(50);
    private static final Duration SHORT = Duration.ofSeconds(1);
    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private final BlockingQueue<String> atServer = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> atClient = new LinkedBlockingQueue<>();
    private final BlockingQueue<Channel> accepted = new LinkedBlockingQueue<>();
    private final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();

    @Test
    void aStationWithACertificateIsKnownByItsName() throws Exception {
        final ServerKey own = key("station.p12", "station");
        try (SecureCollector collector = collectorThatAsks();
                SecureStation station = new SecureStation(ClientCertificates.station(own, authority()))) {
            final Connection connection = connect(station, collector);
            connection.send(new Login("north-pier", "secret"));
            assertThat(this.ready.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
            final Channel channel = this.accepted.poll(5, TimeUnit.SECONDS);
            assertThat(channel.eventLoop().submit(() -> ClientCertificates.commonNames(channel))
                    .get(5, TimeUnit.SECONDS)).isEqualTo(List.of("north-pier"));
        }
    }

    @Test
    void aStationCannotLogInUnderAnotherName() throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = collectorThatAsks();
                SecureStation station = new SecureStation(
                        ClientCertificates.station(key("station.p12", "station"), authority()))) {
            final Connection connection = connect(station, collector);
            connection.onClose(closed::complete);
            connection.send(new Login("south-pier", "secret"));
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.ready).isNotDone();
        }
    }

    @Test
    void onlyTheOneCommonNameOfACertificateCounts() throws Exception {
        final Path company = TestCertificates.signedFor("CN=north-pier, O=Weather, C=DE", "company.p12",
                "-ext", "san=dns:south-pier");
        assertThat(admits(company, "north-pier")).isTrue();
        assertThat(admits(company, "north-pier,O=Weather,C=DE")).isFalse();
        assertThat(admits(company, "Weather")).isFalse();
        assertThat(admits(company, "south-pier")).isFalse();
        assertThat(admits(company, "North-Pier")).isFalse();
        // \\22 is a quotation mark. Written as one, it does not reach a program on Windows.
        final Path comma = TestCertificates.signedFor("CN=north\\, \\22old\\22 pier", "comma.p12");
        assertThat(admits(comma, "north, \"old\" pier")).isTrue();
        assertThat(admits(comma, "north")).isFalse();
        final Path two = TestCertificates.signedFor("CN=north-pier, CN=south-pier", "two-names.p12");
        assertThat(admits(two, "north-pier")).isFalse();
        assertThat(admits(two, "south-pier")).isFalse();
        final Path none = TestCertificates.signedFor("O=north-pier", "no-name.p12");
        assertThat(admits(none, "north-pier")).isFalse();
        assertThat(admits(none, "")).isFalse();
        assertThat(this.atServer).isEmpty();
    }

    /** Returns whether a station with this certificate gets an answer to a login under the name. */
    private boolean admits(final Path certificate, final String name) throws Exception {
        final CompletableFuture<Boolean> admitted = new CompletableFuture<>();
        final CompletableFuture<LoginAccepted> answered = new CompletableFuture<>();
        final ServerKey own = ServerKey.read(certificate, "server", TestCertificates.PASSWORD);
        try (SecureCollector collector = collectorThatAsks();
                SecureStation station = new SecureStation(ClientCertificates.station(own, authority()))) {
            final Connection connection = station.connect("localhost", collector.port(), (phase, established) ->
                    new Station(established, answered, answer -> { }), this.atClient::add);
            connection.onClose(closed -> admitted.complete(false));
            answered.thenAccept(answer -> admitted.complete(true));
            connection.send(new Login(name, "secret"));
            return admitted.get(5, TimeUnit.SECONDS);
        }
    }

    @Test
    void theCertificateOfTheServerIsNoCertificateOfAStation() throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = collectorThatAsks();
                SecureStation station = new SecureStation(
                        ClientCertificates.station(key("server.p12", "server"), authority()))) {
            connect(station, collector).onClose(closed::complete);
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS))
                    .contains("Extended key usage does not permit use for TLS client authentication");
        }
    }

    @Test
    void aStationWithoutACertificateIsRefused() throws Exception {
        assertRefusedByTheCollector(TrustedAuthorities.in(TestCertificates.file("trust.p12"),
                TestCertificates.PASSWORD));
    }

    @Test
    void aStationWithACertificateOfItsOwnIsRefused() throws Exception {
        final ServerKey unknown = ServerKey.read(TestCertificates.selfSigned("self.p12"), "server",
                TestCertificates.PASSWORD);
        assertRefusedByTheCollector(ClientCertificates.station(unknown, authority()));
    }

    @Test
    void aConnectionStartsTlsAfterItsFirstPacket() throws Exception {
        try (SecureCollector collector = greetingCollector();
                SecureStation station = new SecureStation(LateTls.station(authority()))) {
            final Connection connection = greet(station, collector, CollectorBytes.UNCHANGED);
            connection.send(new StartTls(1));
            assertThat(this.ready.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
            assertThat(connection.phase()).isEqualTo(StationProtocol.LOGIN);
        }
        assertThat(this.atServer).isEmpty();
        assertThat(this.atClient).isEmpty();
    }

    @Test
    void aSecondLoginOfAConnectionIsNotChecked() throws Exception {
        final BlockingQueue<Login> checked = new LinkedBlockingQueue<>();
        final CompletableFuture<GreetingCollector> listener = new CompletableFuture<>();
        try (SecureCollector collector = greetingCollector(LONG, (own, encryption) -> {
            listener.complete(new GreetingCollector(own, encryption, checked::add));
            return listener.join();
        }); SecureStation station = new SecureStation(LateTls.station(authority()))) {
            final Connection connection = greet(station, collector, CollectorBytes.UNCHANGED);
            connection.send(new StartTls(1));
            this.ready.get(5, TimeUnit.SECONDS);
            listener.get(5, TimeUnit.SECONDS).onLogin(new Login("south-pier", "secret"));
            assertThat(checked).containsExactly(new Login("north-pier", "secret"));
        }
    }

    @Test
    void aChangedFirstPacketIsNoticed() throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = greetingCollector();
                SecureStation station = new SecureStation(LateTls.station(authority()))) {
            final Connection connection = greet(station, collector, CollectorBytes.CHANGED);
            connection.onClose(closed::complete);
            connection.send(new StartTls(2));
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS)).contains("AC3005");
            assertThat(this.ready).isNotDone();
        }
    }

    @Test
    void theCollectorClosesAStationThatIsSilentBeforeTheSwitch() throws Exception {
        try (SecureCollector collector = greetingCollector(SHORT, this::collector);
                Socket silent = new Socket(InetAddress.getLoopbackAddress(), collector.port())) {
            silent.setSoTimeout(5_000);
            assertThat(silent.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void theCollectorClosesAStationThatIsSilentAfterTheHandshake() throws Exception {
        final CompletableFuture<Object> encrypted = new CompletableFuture<>();
        assertTheCollectorCloses(encrypted, (own, encryption) ->
                new SilentAfterTheHandshake(own, encryption, encrypted));
    }

    @Test
    void theCollectorClosesAStationThatNeverLogsIn() throws Exception {
        final CompletableFuture<Object> confirmed = new CompletableFuture<>();
        assertTheCollectorCloses(confirmed, (own, encryption) ->
                new SilentAfterTheConfirmation(station(own, encryption), confirmed));
    }

    @Test
    void theStationClosesACollectorThatIsSilentBeforeTheSwitch() throws Exception {
        try (ServerSocket silent = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            assertTheStationCloses(silent.getLocalPort());
        }
    }

    @Test
    void theStationClosesACollectorThatIsSilentAfterTheHandshake() throws Exception {
        final CompletableFuture<Object> encrypted = new CompletableFuture<>();
        try (SecureCollector collector = greetingCollector(LONG, (own, encryption) ->
                new SilentAfterTheHandshake(own, encryption, encrypted))) {
            assertTheStationCloses(collector.port());
            assertThat(encrypted).isDone();
        }
    }

    @Test
    void theLimitEndsWithTheLogin() throws Exception {
        final BlockingQueue<TlsSwitch> switches = new LinkedBlockingQueue<>();
        try (SecureCollector collector = greetingCollector(LONG, (own, encryption) -> {
            switches.add(encryption);
            return collector(own, encryption);
        }); SecureStation station = new SecureStation(LateTls.station(authority()))) {
            final Connection connection = greet(station, collector.port(), CollectorBytes.UNCHANGED, LONG,
                    (own, encryption) -> {
                        switches.add(encryption);
                        return station(own, encryption);
                    });
            connection.send(new StartTls(1));
            this.ready.get(5, TimeUnit.SECONDS);
            assertThat(switches).isNotEmpty().allMatch(encryption -> encryption.deadline().isCancelled());
        }
    }

    /** Asserts that the station got as far as {@code reached}, and that the collector then closed the connection. */
    private void assertTheCollectorCloses(final CompletableFuture<Object> reached,
            final BiFunction<Connection, TlsSwitch, PacketListener> silent) throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = greetingCollector(SHORT, this::collector);
                SecureStation station = new SecureStation(LateTls.station(authority()))) {
            final Connection connection = greet(station, collector.port(), CollectorBytes.UNCHANGED, LONG, silent);
            connection.onClose(closed::complete);
            connection.send(new StartTls(1));
            reached.get(5, TimeUnit.SECONDS);
            closed.get(5, TimeUnit.SECONDS);
        }
    }

    private void assertTheStationCloses(final int port) throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureStation station = new SecureStation(LateTls.station(authority()))) {
            final Connection connection = greet(station, port, CollectorBytes.UNCHANGED, SHORT, this::station);
            connection.onClose(closed::complete);
            connection.send(new StartTls(1));
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.ready).isNotDone();
        }
    }

    private GreetingCollector collector(final Connection connection, final TlsSwitch encryption) {
        return new GreetingCollector(connection, encryption, new Login("north-pier", "secret")::equals);
    }

    private GreetingStation station(final Connection connection, final TlsSwitch encryption) {
        return new GreetingStation(connection, encryption, this.ready);
    }

    private void assertRefusedByTheCollector(final CryptoStage tls) throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = collectorThatAsks(); SecureStation station = new SecureStation(tls)) {
            final Connection connection = connect(station, collector);
            connection.onClose(closed::complete);
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS))
                    .endsWith("(certificate_required) Empty client certificate chain");
            assertThat(this.atClient.poll(5, TimeUnit.SECONDS))
                    .endsWith("(certificate_required) Received fatal alert: certificate_required");
        }
    }

    private Connection connect(final SecureStation station, final SecureCollector collector) throws Exception {
        return station.connect("localhost", collector.port(),
                (phase, connection) -> new Station(connection, this.ready, answer -> { }), this.atClient::add);
    }

    private SecureCollector collectorThatAsks() throws Exception {
        final CertifiedChannel channels = new CertifiedChannel(
                ClientCertificates.collector(key("server.p12", "server"), authority()),
                login -> login.token().equals("secret"), reading -> { }, this.atServer::add);
        return new SecureCollector(ANY_PORT, new ChannelInitializer<>() {
            @Override
            protected void initChannel(final Channel channel) {
                channels.initChannel(channel);
                OwnCryptoStageTest.this.accepted.add(channel);
            }
        });
    }

    private SecureCollector greetingCollector() throws Exception {
        return greetingCollector(LONG, this::collector);
    }

    private SecureCollector greetingCollector(final Duration limit,
            final BiFunction<Connection, TlsSwitch, PacketListener> listeners) throws Exception {
        return new SecureCollector(ANY_PORT, new GreetingChannel(LateTls.collector(key("server.p12", "server")),
                limit, listeners, this.atServer::add));
    }

    private Connection greet(final SecureStation station, final SecureCollector collector,
                             final CollectorBytes bytes) throws Exception {
        return greet(station, collector.port(), bytes, LONG, this::station);
    }

    private Connection greet(final SecureStation station, final int port, final CollectorBytes bytes,
            final Duration limit, final BiFunction<Connection, TlsSwitch, PacketListener> listeners) throws Exception {
        final CryptoStage tls = LateTls.station(authority());
        final ConnexChannel connex = ConnexChannel.forProtocol(GreetingProtocol.create(), PacketDirection.TO_INITIATOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final Channel channel = station.open("localhost", port);
        return channel.eventLoop().submit(() -> {
            final TlsSwitch encryption = TlsSwitch.on(channel, tls, CryptoHandover.Role.INITIATOR, limit);
            final Connection connection = connex.install(channel,
                    (phase, established) -> listeners.apply(established, encryption));
            if (bytes == CollectorBytes.CHANGED) {
                channel.pipeline().addFirst(new ChangedVersion());
            }
            channel.pipeline().addLast(new ConnectionFailures(this.atClient::add));
            channel.config().setAutoRead(true);
            return connection;
        }).get(5, TimeUnit.SECONDS);
    }

    private static ServerKey key(final String file, final String alias) throws Exception {
        return ServerKey.read(TestCertificates.file(file), alias, TestCertificates.PASSWORD);
    }

    private static TrustManager authority() throws Exception {
        return TrustedAuthorities.trustManager(TestCertificates.authorities());
    }

    private enum CollectorBytes { UNCHANGED, CHANGED }

    /** Plays either end: switches to TLS, and then sends nothing. */
    private record SilentAfterTheHandshake(Connection connection, TlsSwitch encryption,
                                           CompletableFuture<Object> encrypted)
            implements StartTlsListener, TlsReadyListener, ConfirmationListener, LoginListener, LoginAnswerListener {

        @Override
        public void onStartTls(final StartTls packet) {
            this.connection.send(new TlsReady());
            switchToTls();
        }

        @Override
        public void onTlsReady(final TlsReady packet) {
            switchToTls();
        }

        @Override
        public void onConfirmation(final Confirmation packet) {
            // Stays silent on purpose.
        }

        @Override
        public void onLogin(final Login packet) {
            // Stays silent on purpose.
        }

        @Override
        public void onLoginAccepted(final LoginAccepted packet) {
            // Stays silent on purpose.
        }

        private void switchToTls() {
            this.encryption.startTls(this.connection);
            this.encryption.tls().handshakeFuture().addListener(handshake -> {
                if (handshake.isSuccess()) {
                    this.encrypted.complete(handshake);
                }
            });
        }
    }

    /** Plays a station that confirms the clear part, and then does not log in. */
    private record SilentAfterTheConfirmation(GreetingStation station, CompletableFuture<Object> confirmed)
            implements TlsReadyListener, ConfirmationListener, LoginAnswerListener {

        @Override
        public void onTlsReady(final TlsReady packet) {
            this.station.onTlsReady(packet);
        }

        @Override
        public void onConfirmation(final Confirmation packet) {
            this.confirmed.complete(packet);
        }

        @Override
        public void onLoginAccepted(final LoginAccepted packet) {
            this.station.onLoginAccepted(packet);
        }
    }
}
