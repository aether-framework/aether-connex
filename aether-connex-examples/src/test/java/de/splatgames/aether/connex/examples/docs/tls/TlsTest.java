package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseAttributes;
import de.splatgames.aether.connex.api.protocol.SecurityLevel;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.crypto.TlsCryptoStage;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.testkit.EmbeddedProtocolTest;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.ssl.NotSslRecordException;
import io.netty.handler.ssl.SslHandler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;
import java.security.cert.PKIXParameters;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.List;
import java.util.Scanner;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.X509TrustManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
class TlsTest {

    private static final String SSL = "javax.net.ssl.SSL";
    private static final String HANDSHAKE = "javax.net.ssl.SSLHandshakeException: ";
    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> atServer = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> atClient = new LinkedBlockingQueue<>();

    @Test
    void aStationReportsOverTls() throws Exception {
        try (SecureCollector collector = collector(serverTls(TestCertificates.file("server.p12")));
                SecureStation station = new SecureStation(clientTls())) {
            for (final String host : new String[] {"localhost", "127.0.0.1"}) {
                final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
                final CompletableFuture<ReadingStored> stored = new CompletableFuture<>();
                final Connection connection = station.connect(host, collector.port(),
                        (phase, established) -> new Station(established, ready, stored::complete), this.atClient::add);
                connection.send(new Login("north-pier", "secret"));
                assertThat(ready.get(5, TimeUnit.SECONDS)).isEqualTo(new LoginAccepted(60));
                connection.send(new Reading(1, -125));
                assertThat(this.readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125));
                // A close with an unread answer resets the TCP connection, which the server reports as a failure.
                assertThat(stored.get(5, TimeUnit.SECONDS)).isEqualTo(new ReadingStored(1));
                connection.close();
            }
        }
        assertThat(this.atServer).isEmpty();
        assertThat(this.atClient).isEmpty();
    }

    @Test
    void anUnknownAuthorityIsRefused() throws Exception {
        assertRefused(TestCertificates.selfSigned("self.p12"), "localhost",
                "(certificate_unknown) PKIX path building failed: "
                        + "sun.security.provider.certpath.SunCertPathBuilderException: "
                        + "unable to find valid certification path to requested target",
                "(certificate_unknown) Received fatal alert: certificate_unknown");
    }

    @Test
    void anotherNameIsRefused() throws Exception {
        assertRefused(TestCertificates.signed("other.p12", "-ext", "san=dns:collector.example"), "localhost",
                "(certificate_unknown) No subject alternative DNS name matching localhost found.",
                "(certificate_unknown) Received fatal alert: certificate_unknown");
    }

    @Test
    void anAddressThatTheCertificateDoesNotNameIsRefused() throws Exception {
        assertRefused(TestCertificates.signed("name-only.p12", "-ext", "san=dns:localhost"), "127.0.0.1",
                "(certificate_unknown) No subject alternative names matching IP address 127.0.0.1 found",
                "(certificate_unknown) Received fatal alert: certificate_unknown");
    }

    @Test
    void aCertificateWithoutNamesIsRefused() throws Exception {
        final Path unnamed = TestCertificates.signedFor("CN=collector", "unnamed.p12");
        assertRefused(unnamed, "localhost", "(certificate_unknown) No name matching localhost found",
                "(certificate_unknown) Received fatal alert: certificate_unknown");
        assertRefused(unnamed, "127.0.0.1", "(certificate_unknown) No subject alternative names present",
                "(certificate_unknown) Received fatal alert: certificate_unknown");
    }

    @Test
    void aTrustStoreWithoutAnAuthorityIsNoticedAtTheStart(@TempDir final Path folder) throws Exception {
        final KeyStore empty = KeyStore.getInstance("PKCS12");
        empty.load(null, null);
        final Path file = folder.resolve("trust.p12");
        try (OutputStream out = Files.newOutputStream(file)) {
            empty.store(out, TestCertificates.PASSWORD);
        }
        assertThatThrownBy(() -> TrustedAuthorities.in(file, TestCertificates.PASSWORD))
                .isInstanceOf(KeyStoreException.class).hasMessageStartingWith("No authority in ");
        assertThatThrownBy(() -> new PKIXParameters(empty))
                .hasMessage("the trustAnchors parameter must be non-empty");
        assertRefused(TlsCryptoStage.forInitiator(TrustedAuthorities.trustManager(empty)),
                TestCertificates.file("server.p12"), "localhost", "(internal_error) Unhandled exception",
                "(internal_error) Received fatal alert: internal_error");
    }

    @Test
    void aWrongAliasOrPasswordIsNoticedAtTheStart() {
        final Path file = TestCertificates.file("server.p12");
        assertThatThrownBy(() -> ServerKey.read(file, "collector", TestCertificates.PASSWORD))
                .isInstanceOf(KeyStoreException.class).hasMessage("No key collector in " + file);
        assertThatThrownBy(() -> ServerKey.read(file, "server", "guessed".toCharArray()))
                .isInstanceOf(IOException.class).hasMessage("keystore password was incorrect");
    }

    @Test
    void aClientThatKnowsOnlyAnOldVersionIsRefused() throws Exception {
        try (SecureCollector collector = collector(serverTls(TestCertificates.file("server.p12")));
                SSLSocket socket = (SSLSocket) SSLContext.getDefault().getSocketFactory()
                        .createSocket(InetAddress.getLoopbackAddress(), collector.port())) {
            socket.setSoTimeout(5_000);
            socket.setEnabledProtocols(new String[] {"TLSv1.2"});
            assertThatThrownBy(socket::startHandshake).isInstanceOf(IOException.class);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS)).isEqualTo(HANDSHAKE
                    + "(protocol_version) The client supported protocol versions [TLSv1.2] are not accepted by server "
                    + "preferences [TLSv1.3]");
        }
    }

    @Test
    void aConnectionThatCannotBeInstalledIsClosed() throws Exception {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                SecureStation station = new SecureStation(handover -> {
                    throw new IllegalStateException("no stage");
                })) {
            server.setSoTimeout(5_000);
            assertThatThrownBy(() -> station.connect("localhost", server.getLocalPort(),
                    (phase, connection) -> new Station(connection, new CompletableFuture<>(), answer -> { }),
                    this.atClient::add)).hasRootCauseMessage("no stage");
            try (Socket accepted = server.accept()) {
                accepted.setSoTimeout(5_000);
                assertThat(accepted.getInputStream().read()).isEqualTo(-1);
            }
        }
    }

    @Test
    void anExpiredCertificateIsRefused() throws Exception {
        assertRefused(TestCertificates.signed("expired.p12", "-ext", "san=dns:localhost", "-startdate", "-10d",
                        "-validity", "5"), "localhost",
                "(certificate_expired) PKIX path validation failed: "
                        + "java.security.cert.CertPathValidatorException: validity check failed",
                "(certificate_expired) Received fatal alert: certificate_expired");
    }

    @Test
    void aClientOfTheJdkAuthoritiesRefusesTheTestAuthority() throws Exception {
        assertRefused(TrustedAuthorities.ofTheJdk(), TestCertificates.file("server.p12"), "localhost",
                "(certificate_unknown) PKIX path building failed: "
                        + "sun.security.provider.certpath.SunCertPathBuilderException: "
                        + "unable to find valid certification path to requested target",
                "(certificate_unknown) Received fatal alert: certificate_unknown");
    }

    @Test
    void theTokenOfAClientWithoutTlsIsNotReported() throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = collector(serverTls(TestCertificates.file("server.p12")))) {
            final Connection station = Connex.client(StationProtocol.create(),
                    new InetSocketAddress(InetAddress.getLoopbackAddress(), collector.port()),
                    StationProtocol.MAX_FRAME_LENGTH, (phase, connection) ->
                            new Station(connection, new CompletableFuture<>(), answer -> { }));
            station.onClose(closed::complete);
            station.send(new Login("north-pier", "secret"));
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS)).isEqualTo("The peer did not send TLS");
            assertThat(this.atServer).isEmpty();
            assertThat(this.readings).isEmpty();
        }
    }

    @Test
    void theTextOfNettyWouldContainTheToken() {
        final EmbeddedChannel channel = new EmbeddedChannel(new SslHandler(serverEngine()));
        final String token = HexFormat.of().formatHex("secret".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> channel.writeInbound(
                Unpooled.copiedBuffer("north-pier secret", StandardCharsets.UTF_8)))
                .hasRootCauseInstanceOf(NotSslRecordException.class)
                .satisfies(failure -> {
                    assertThat(failure).hasMessageContaining("not an SSL/TLS record: ").hasMessageContaining(token);
                    assertThat(ConnectionFailures.line(failure)).isEqualTo("The peer did not send TLS");
                    assertThat(ConnectionFailures.line(failure.getCause())).isEqualTo("The peer did not send TLS");
                });
        channel.finishAndReleaseAll();
    }

    @Test
    void aReportIsOneShortLine() {
        assertThat(ConnectionFailures.line(new IOException("first\nsecond" + "x".repeat(1000))))
                .hasSize(300).startsWith("java.io.IOException: first second");
        assertThat(ConnectionFailures.line(new IOException("\u009b31m\u202e\u2028"))).endsWith(":  31m  ");
    }

    private static void failInACodec() {
        throw new DecoderException(new IllegalArgumentException("secret"));
    }

    @Test
    void theTextOfAnotherExceptionIsNotReported() {
        for (final Runnable reads : List.<Runnable>of(() -> Integer.parseInt("secret"), () -> UUID.fromString("secret"),
                () -> new Scanner("secret").nextInt(), TlsTest::failInACodec)) {
            assertThatThrownBy(reads::run).satisfies(failure ->
                    assertThat(ConnectionFailures.line(failure)).contains("Exception at ").doesNotContain("secret"));
        }
    }

    @Test
    void connexClientCannotOpenAnEncryptedPhase() throws Exception {
        try (Connex.Server server = Connex.server(StationProtocol.create(), ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                collectorListeners())) {
            assertThatThrownBy(() -> Connex.client(SecureProtocol.create(SecurityLevel.ENCRYPTED),
                    server.localAddress(), StationProtocol.MAX_FRAME_LENGTH,
                    (phase, connection) -> new Station(connection,
                            new CompletableFuture<>(), answer -> { })))
                    .hasMessageContaining("AC3004")
                    .hasMessageContaining("phase \"login\" requires a channel that is ENCRYPTED");
        }
    }

    /** A tier of the testkit has no TLS, so a test builds the same table with the other level. */
    @Test
    void aTestWithoutTlsUsesTheTableInPlaintext() {
        final class Tier extends EmbeddedProtocolTest {
            private void open(final SecurityLevel level) {
                connect(SecureProtocol.create(level), collectorListeners(), (phase, connection) ->
                        new Station(connection, new CompletableFuture<>(), answer -> { }),
                        StationProtocol.MAX_FRAME_LENGTH);
            }
        }
        assertThatThrownBy(() -> new Tier().open(SecurityLevel.ENCRYPTED)).hasMessageContaining("AC3004");
        new Tier().open(SecurityLevel.PLAINTEXT);
    }

    @Test
    void anEncryptedPhaseIsNotFollowedByAPlainOne() {
        assertThatThrownBy(() -> new PacketRegistry()
                .declarePhase(StationProtocol.LOGIN,
                        PhaseAttributes.defaults().withSecurityLevel(SecurityLevel.ENCRYPTED))
                .declarePhase(StationProtocol.REPORTING)
                .declareInitialPhase(StationProtocol.LOGIN)
                .declareTransition(StationProtocol.LOGIN, StationProtocol.REPORTING)
                .register(StationProtocol.LOGIN, PacketDirection.TO_ACCEPTOR, 0, Login.class, LoginListener.class,
                        Login.CODEC)
                .register(StationProtocol.REPORTING, PacketDirection.TO_ACCEPTOR, 1, Reading.class,
                        ReadingListener.class, Reading.CODEC)
                .build())
                .hasMessageContaining("AC1018")
                .hasMessageContaining("Phase \"login\" requires ENCRYPTED and is declared to be followed by phase "
                        + "\"reporting\", which requires only PLAINTEXT.");
    }

    @Test
    void aTrustManagerWithoutTheEngineIsRefused() {
        assertThatThrownBy(() -> TlsCryptoStage.forInitiator(new AcceptsNobody()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("is not a javax.net.ssl.X509ExtendedTrustManager");
    }

    private static SSLEngine serverEngine() {
        try {
            final SSLEngine engine = SSLContext.getDefault().createSSLEngine();
            engine.setUseClientMode(false);
            return engine;
        } catch (final NoSuchAlgorithmException missing) {
            throw new IllegalStateException(missing);
        }
    }

    private void assertRefused(final Path key, final String host, final String client, final String server)
            throws Exception {
        assertRefused(clientTls(), key, host, client, server);
    }

    private void assertRefused(final CryptoStage tls, final Path key, final String host, final String client,
                               final String server) throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = collector(serverTls(key)); SecureStation station = new SecureStation(tls)) {
            final Connection connection = station.connect(host, collector.port(), (phase, established) ->
                    new Station(established, new CompletableFuture<>(), answer -> { }), this.atClient::add);
            connection.onClose(closed::complete);
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.atClient.poll(5, TimeUnit.SECONDS)).startsWith(SSL).endsWith("Exception: " + client);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS)).startsWith(SSL).endsWith("Exception: " + server);
        }
    }

    private SecureCollector collector(final CryptoStage tls) throws Exception {
        return new SecureCollector(ANY_PORT, new CollectorChannel(tls, collectorListeners(), this.atServer::add));
    }

    private ListenerFactory collectorListeners() {
        return (phase, connection) ->
                new Collector(connection, new Login("north-pier", "secret")::equals, this.readings::add);
    }

    private static CryptoStage serverTls(final Path key) throws Exception {
        return ServerKey.read(key, "server", TestCertificates.PASSWORD).tls();
    }

    private static CryptoStage clientTls() throws Exception {
        return TrustedAuthorities.in(TestCertificates.file("trust.p12"), TestCertificates.PASSWORD);
    }

    private static final class AcceptsNobody implements X509TrustManager {

        @Override
        public void checkClientTrusted(final X509Certificate[] chain, final String type)
                throws CertificateException {
            throw new CertificateException("refused");
        }

        @Override
        public void checkServerTrusted(final X509Certificate[] chain, final String type)
                throws CertificateException {
            throw new CertificateException("refused");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }
}
