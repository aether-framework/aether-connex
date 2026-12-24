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
import io.netty.handler.ssl.NotSslRecordException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.X509TrustManager;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
class TlsTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> atServer = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> atClient = new LinkedBlockingQueue<>();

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
    void aClientWithoutTlsIsDisconnected() throws Exception {
        try (SecureCollector collector = collector(serverTls(TestCertificates.file("server.p12")));
                Socket socket = new Socket(InetAddress.getLoopbackAddress(), collector.port())) {
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(new byte[] {5, 0, 3, 'a', 'd', 'a'});
            socket.getOutputStream().flush();
            final Throwable failure = this.atServer.poll(5, TimeUnit.SECONDS);
            assertThat(failure).hasRootCauseInstanceOf(NotSslRecordException.class);
            assertThat(failure).hasRootCauseMessage("not an SSL/TLS record: 050003616461");
            assertThat(this.readings).isEmpty();
        }
    }

    @Test
    void connexClientCannotOpenAnEncryptedPhase() throws Exception {
        try (Connex.Server server = Connex.server(StationProtocol.create(), ANY_PORT, StationProtocol.MAX_FRAME_LENGTH,
                collectorListeners())) {
            assertThatThrownBy(() -> Connex.client(SecureProtocol.create(), server.localAddress(),
                    StationProtocol.MAX_FRAME_LENGTH, (phase, connection) -> new Station(connection,
                            new CompletableFuture<>(), answer -> { })))
                    .hasMessageContaining("AC3004")
                    .hasMessageContaining("phase \"login\" requires a channel that is ENCRYPTED");
        }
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
            assertThat(this.atClient.poll(5, TimeUnit.SECONDS)).hasCauseInstanceOf(SSLHandshakeException.class)
                    .cause().hasMessage(client);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS)).hasCauseInstanceOf(SSLHandshakeException.class)
                    .cause().hasMessage(server);
        }
    }

    private SecureCollector collector(final CryptoStage tls) throws Exception {
        return new SecureCollector(ANY_PORT, tls, collectorListeners(), this.atServer::add);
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
