package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.DecoderException;
import io.netty.handler.ssl.NotSslRecordException;
import io.netty.handler.ssl.SslHandler;
import org.junit.jupiter.api.Test;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

class FailureTest {

    private final Protocol protocol = StationProtocol.create();
    private final BlockingQueue<String> log = new LinkedBlockingQueue<>();
    private final BlockingQueue<Integer> confirmed = new LinkedBlockingQueue<>();
    private final CompletableFuture<Connection> closed = new CompletableFuture<>();

    @Test
    void aStorageThatFailsClosesTheConnectionIfNobodyCatchesIt() throws Exception {
        try (CollectorWithFailureLog server = new CollectorWithFailureLog(Output.ANY_PORT, this.protocol,
                (phase, connection) -> new Collector(connection, login -> true, FailureTest::store), this::write)) {
            sendReadings(server.address(), 1, 2, 3);
            assertThat(this.closed.get(5, TimeUnit.SECONDS)).isNotNull();
            assertThat(this.confirmed).doesNotContain(2, 3);
            assertThat(this.log.poll(5, TimeUnit.SECONDS)).startsWith("Failure in our own code, Connection[peer=")
                    .endsWith(", phase=reporting] java.io.UncheckedIOException: java.io.IOException: disk full");
        }
    }

    @Test
    void aStorageFailureThatIsCaughtLeavesTheConnectionOpen() throws Exception {
        final ListenerFactory careful = (PhaseId phase, Connection connection) ->
                phase.equals(StationProtocol.LOGIN)
                        ? new Collector(connection, login -> true, FailureTest::store)
                        : new CarefulReadings(connection, FailureTest::store, this::write);
        try (Connex.Server server = Connex.server(this.protocol, Output.ANY_PORT,
                StationProtocol.MAX_FRAME_LENGTH, careful)) {
            final Connection station = sendReadings(server.localAddress(), 1, 2, 3);
            assertThat(this.confirmed.poll(5, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(this.confirmed.poll(5, TimeUnit.SECONDS)).isEqualTo(3);
            assertThat(this.closed).isNotDone();
            assertThat(this.log.poll(5, TimeUnit.SECONDS))
                    .isEqualTo("Reading 2 is not stored java.io.UncheckedIOException: java.io.IOException: disk full");
            station.close();
        }
    }

    @Test
    void aWebBrowserIsRefusedByItsFirstLetters() throws Exception {
        final String request = "GET / HTTP/1.1\r\nHost: collector.example\r\n"
                + "User-Agent: curl/8.5.0\r\nAccept: */*\r\n\r\n";
        assertThat(refusalOf(request.getBytes(StandardCharsets.US_ASCII)))
                .contains("Packet id 69 is not registered in this phase and direction");
    }

    @Test
    void aTlsClientIsRefusedByItsFirstRecord() throws Exception {
        final byte[] record = new byte[517];
        System.arraycopy(new byte[] {22, 3, 1, 2, 0, 1, 0, 1, (byte) 252, 3, 3}, 0, record, 0, 11);
        assertThat(refusalOf(record)).contains("Packet id 3 is not registered in this phase and direction");
    }

    @Test
    void aStrangerWithoutTlsIsNotAFailureOfOurOwnCode() throws Exception {
        final SSLEngine engine = SSLContext.getDefault().createSSLEngine();
        engine.setUseClientMode(false);
        final EmbeddedChannel channel = new EmbeddedChannel(new SslHandler(engine));
        final Connection connection = ConnexChannel.forProtocol(this.protocol, PacketDirection.TO_ACCEPTOR,
                StationProtocol.MAX_FRAME_LENGTH).install(channel,
                (phase, installing) -> new Collector(installing, login -> true, reading -> { }));
        channel.pipeline().addLast(new FailureLog(connection, this::write));
        channel.writeInbound(Unpooled.copiedBuffer("GET / HTTP/1.1\r\n\r\n", StandardCharsets.US_ASCII));
        assertThat(this.log.poll()).isEqualTo("TLS refused Connection[peer=embedded, phase=login]");
        assertThat(channel.isOpen()).isFalse();
        channel.finishAndReleaseAll();
    }

    @Test
    void theTokenOfAStationWithoutTlsIsNotInTheLog() throws Exception {
        final byte[] login = "\0\nnorth-pier\6secret".getBytes(StandardCharsets.US_ASCII);
        final NotSslRecordException raw = new NotSslRecordException(
                "not an SSL/TLS record: " + HexFormat.of().formatHex(login));
        for (final Exception refused : List.of(new DecoderException(raw), raw)) {
            final EmbeddedChannel channel = new EmbeddedChannel();
            final Connection connection = ConnexChannel.forProtocol(this.protocol, PacketDirection.TO_ACCEPTOR,
                    StationProtocol.MAX_FRAME_LENGTH).install(channel,
                    (phase, installing) -> new Collector(installing, known -> true, reading -> { }));
            channel.pipeline().addLast(new FailureLog(connection, (line, failure) -> {
                final StringWriter printed = new StringWriter().append(line);
                if (failure != null) {
                    failure.printStackTrace(new PrintWriter(printed));
                }
                this.log.add(printed.toString());
            }));
            channel.pipeline().fireExceptionCaught(refused);
            assertThat(channel.isOpen()).isFalse();
            channel.finishAndReleaseAll();
        }
        assertThat(this.log).hasSize(2).allSatisfy(line -> assertThat(line).startsWith("TLS refused ")
                .doesNotContain("secret", HexFormat.of().formatHex("secret".getBytes(StandardCharsets.US_ASCII))));
    }

    @Test
    void theRefusalsAreCounted() throws Exception {
        final StationCounters counters = new StationCounters();
        final MeasuredServer server = new MeasuredServer(this.protocol, counters);
        try (server) {
            final Connection station = sendReadings(server.address(), 1, 3);
            assertThat(this.confirmed.poll(5, TimeUnit.SECONDS)).isEqualTo(1);
            assertThat(this.confirmed.poll(5, TimeUnit.SECONDS)).isEqualTo(3);
            station.close();
            this.closed.get(5, TimeUnit.SECONDS);
            write(server.address(), new byte[] {2, 9, 9});
            write(server.address(), new byte[] {(byte) 0xff, 0x7f});
        }
        assertThat(counters.opened.sum()).isEqualTo(3);
        assertThat(counters.open()).isZero();
        assertThat(counters.readings.sum()).isEqualTo(2);
        assertThat(counters.refused.toString()).contains("AC4010=1", "AC2011=1");
    }

    private String refusalOf(final byte[] bytes) throws Exception {
        try (CollectorWithFailureLog server = new CollectorWithFailureLog(Output.ANY_PORT, this.protocol,
                (phase, connection) -> new Collector(connection, login -> true, reading -> { }), this::write)) {
            write(server.address(), bytes);
            return this.log.poll(5, TimeUnit.SECONDS);
        }
    }

    private static void write(final InetSocketAddress address, final byte[] bytes) throws IOException {
        try (Socket peer = new Socket(address.getAddress(), address.getPort())) {
            peer.setSoTimeout(5_000);
            peer.getOutputStream().write(bytes);
            try {
                assertThat(peer.getInputStream().read()).isEqualTo(-1);
            } catch (final IOException reset) {
                assertThat(reset).hasMessageContaining("reset");
            }
        }
    }

    private Connection sendReadings(final InetSocketAddress address, final int... numbers) throws Exception {
        final CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        final Consumer<ReadingStored> stored = answer -> this.confirmed.add(answer.number());
        final Connection station = Connex.client(this.protocol, address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Station(connection, ready, stored));
        station.onClose(this.closed::complete);
        station.send(new Login("north-pier", "secret"));
        ready.get(5, TimeUnit.SECONDS);
        for (final int number : numbers) {
            station.send(new Reading(number, -125));
        }
        return station;
    }

    private void write(final String message, final Throwable failure) {
        this.log.add(failure == null ? message : message + " " + failure);
    }

    private static void store(final Reading reading) {
        if (reading.number() == 2) {
            throw new UncheckedIOException(new IOException("disk full"));
        }
    }
}
