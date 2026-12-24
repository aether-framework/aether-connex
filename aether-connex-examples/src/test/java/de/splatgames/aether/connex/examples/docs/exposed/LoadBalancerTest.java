package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class LoadBalancerTest {

    private static final byte[] LOGIN =
            HexFormat.of().parseHex("13" + "00" + "0a6e6f7274682d70696572" + "06736563726574");
    private static final String LINE = "PROXY TCP4 192.0.2.7 192.0.2.1 50000 7000\r\n";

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
        try (OwnServer server = behindABalancer()) {
            try (Socket balancer = connect(server)) {
                balancer.setSoTimeout(5_000);
                balancer.getOutputStream().write(bytes(LINE, LOGIN));
                assertThat(balancer.getInputStream().readNBytes(3)).isEqualTo(new byte[]{2, 0, 60});
                assertThat(this.addresses.poll(5, TimeUnit.SECONDS)).isEqualTo(InetAddress.ofLiteral("192.0.2.7"));
            }
            try (Socket slow = connect(server)) {
                slow.setSoTimeout(5_000);
                for (final byte next : bytes(LINE, LOGIN)) {
                    slow.getOutputStream().write(next);
                }
                assertThat(slow.getInputStream().readNBytes(3)).isEqualTo(new byte[]{2, 0, 60});
            }
            assertThat(this.failures).isEmpty();
        }
    }

    @Test
    void theHandlerClosesWithoutTheLine() throws Exception {
        try (OwnServer server = behindABalancer()) {
            assertThat(answerTo(server, bytes("GET / HTTP/1.1\r\n"))).isEqualTo(-1);
            assertThat(answerTo(server, bytes("x".repeat(107)))).isEqualTo(-1);
            assertThat(this.addresses).isEmpty();
        }
    }

    private OwnServer behindABalancer() throws InterruptedException {
        return new OwnServer(channel -> channel.pipeline().addLast(
                new ProxyLine(this.connex, (phase, connection) -> {
                    this.addresses.add(connection.attributes().get(ProxyLine.STATION_ADDRESS));
                    return new Collector(connection, new Login("north-pier", "secret")::equals, reading -> { });
                })), this.failures::add);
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
