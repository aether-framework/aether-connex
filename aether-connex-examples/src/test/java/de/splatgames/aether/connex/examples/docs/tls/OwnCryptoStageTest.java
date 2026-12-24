package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.TrustManager;

import static org.assertj.core.api.Assertions.assertThat;

@Timeout(60)
class OwnCryptoStageTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private final BlockingQueue<Throwable> atServer = new LinkedBlockingQueue<>();
    private final BlockingQueue<Throwable> atClient = new LinkedBlockingQueue<>();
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
            assertThat(channel.eventLoop().submit(() -> ClientCertificates.stationName(channel))
                    .get(5, TimeUnit.SECONDS)).isEqualTo("CN=north-pier");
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
    void aChangedFirstPacketIsNoticed() throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = greetingCollector();
                SecureStation station = new SecureStation(LateTls.station(authority()))) {
            final Connection connection = greet(station, collector, CollectorBytes.CHANGED);
            connection.onClose(closed::complete);
            connection.send(new StartTls(2));
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS)).hasMessageContaining("AC3005");
            assertThat(this.ready).isNotDone();
        }
    }

    private void assertRefusedByTheCollector(final CryptoStage tls) throws Exception {
        final CompletableFuture<Connection> closed = new CompletableFuture<>();
        try (SecureCollector collector = collectorThatAsks(); SecureStation station = new SecureStation(tls)) {
            final Connection connection = connect(station, collector);
            connection.onClose(closed::complete);
            closed.get(5, TimeUnit.SECONDS);
            assertThat(this.atServer.poll(5, TimeUnit.SECONDS)).cause()
                    .hasMessage("(certificate_required) Empty client certificate chain");
            assertThat(this.atClient.poll(5, TimeUnit.SECONDS)).cause()
                    .hasMessage("(certificate_required) Received fatal alert: certificate_required");
        }
    }

    private Connection connect(final SecureStation station, final SecureCollector collector) throws Exception {
        return station.connect("localhost", collector.port(),
                (phase, connection) -> new Station(connection, this.ready, answer -> { }), this.atClient::add);
    }

    private SecureCollector collectorThatAsks() throws Exception {
        final BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
        final CollectorChannel channels = new CollectorChannel(
                ClientCertificates.collector(key("server.p12", "server"), authority()),
                (phase, connection) -> new Collector(connection, new Login("north-pier", "secret")::equals,
                        readings::add), this.atServer::add);
        return new SecureCollector(ANY_PORT, new ChannelInitializer<>() {
            @Override
            protected void initChannel(final Channel channel) {
                channels.initChannel(channel);
                OwnCryptoStageTest.this.accepted.add(channel);
            }
        });
    }

    private SecureCollector greetingCollector() throws Exception {
        final CryptoStage tls = LateTls.collector(key("server.p12", "server"));
        final ConnexChannel connex = ConnexChannel.forProtocol(GreetingProtocol.create(), PacketDirection.TO_ACCEPTOR,
                StationProtocol.MAX_FRAME_LENGTH);
        return new SecureCollector(ANY_PORT, new ChannelInitializer<>() {
            @Override
            protected void initChannel(final Channel channel) {
                final TlsSwitch encryption = new TlsSwitch(channel, tls, CryptoHandover.Role.ACCEPTOR);
                connex.install(channel, (phase, connection) -> new GreetingCollector(connection, encryption));
                channel.pipeline().addLast(new ConnectionFailures(OwnCryptoStageTest.this.atServer::add));
            }
        });
    }

    private Connection greet(final SecureStation station, final SecureCollector collector,
                             final CollectorBytes bytes) throws Exception {
        final CryptoStage tls = LateTls.station(authority());
        final ConnexChannel connex = ConnexChannel.forProtocol(GreetingProtocol.create(), PacketDirection.TO_INITIATOR,
                StationProtocol.MAX_FRAME_LENGTH);
        final Channel channel = station.open("localhost", collector.port());
        return channel.eventLoop().submit(() -> {
            final TlsSwitch encryption = new TlsSwitch(channel, tls, CryptoHandover.Role.INITIATOR);
            final Connection connection = connex.install(channel,
                    (phase, established) -> new GreetingStation(established, encryption, this.ready));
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
}
