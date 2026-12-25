package de.splatgames.aether.connex.examples.docs.compression;

import com.github.luben.zstd.Zstd;
import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.compression.CompressionStage;
import de.splatgames.aether.connex.crypto.CryptoHandover;
import de.splatgames.aether.connex.crypto.CryptoInstaller;
import de.splatgames.aether.connex.crypto.CryptoStage;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.tls.SecureCollector;
import de.splatgames.aether.connex.examples.docs.tls.SecureStation;
import de.splatgames.aether.connex.examples.docs.tls.ServerKey;
import de.splatgames.aether.connex.examples.docs.tls.TestCertificates;
import de.splatgames.aether.connex.examples.docs.tls.TrustedAuthorities;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelInitializer;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
class CompressionTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    private final BlockingQueue<Report> reports = new LinkedBlockingQueue<>();
    private final BlockingQueue<String> failures = new LinkedBlockingQueue<>();

    @Test
    void aReportIsCompressedAndEncrypted() throws Exception {
        final String text = "12:00 -12.5 degrees, wind from the north\n".repeat(200);
        final CryptoStage serverTls = ServerKey.read(TestCertificates.file("server.p12"), "server",
                TestCertificates.PASSWORD).tls();
        final CryptoStage clientTls = TrustedAuthorities.in(TestCertificates.file("trust.p12"),
                TestCertificates.PASSWORD);
        final CompletableFuture<ReportStored> stored = new CompletableFuture<>();
        final ConnexChannel serverSide = ConnexChannel.forProtocol(ReportProtocol.create(),
                PacketDirection.TO_ACCEPTOR, ReportProtocol.MAX_FRAME_LENGTH);
        final ConnexChannel clientSide = ConnexChannel.forProtocol(ReportProtocol.create(),
                PacketDirection.TO_INITIATOR, ReportProtocol.MAX_FRAME_LENGTH);
        try (SecureCollector collector = new SecureCollector(ANY_PORT, new ChannelInitializer<>() {
            @Override
            protected void initChannel(final Channel channel) {
                CryptoInstaller.handOverBeforeInstalling(channel, ReportProtocol.create(), serverTls,
                        CryptoHandover.Role.ACCEPTOR);
                CompressedChannel.install(serverSide, channel, (connection, compression) ->
                        new ReportCollector(connection, compression,
                                new Login("north-pier", "secret")::equals, CompressionTest.this.reports::add),
                        CompressionTest.this.failures::add);
            }
        }); SecureStation station = new SecureStation(clientTls)) {
            final Channel channel = station.open("localhost", collector.port());
            final Connection connection = channel.eventLoop().submit(() -> {
                CryptoInstaller.handOverBeforeInstalling(channel, ReportProtocol.create(), clientTls,
                        CryptoHandover.Role.INITIATOR);
                final Connection installed = CompressedChannel.install(clientSide, channel,
                        (established, compression) -> new ReportStation(established, compression, text, stored),
                        this.failures::add);
                channel.config().setAutoRead(true);
                return installed;
            }).get(5, TimeUnit.SECONDS);
            connection.send(new Login("north-pier", "secret"));
            assertThat(stored.get(5, TimeUnit.SECONDS)).isEqualTo(new ReportStored(text.length()));
            assertThat(this.reports.poll(5, TimeUnit.SECONDS)).isEqualTo(new Report(text));
        }
        assertThat(this.failures).isEmpty();
    }

    /** The login runs beside the event loop, so nothing but the order of its calls keeps both ends in step. */
    @Test
    void compressionBeginsInTimeBehindAnOffloadedLogin() throws Exception {
        final String text = "12:00 -12.5 degrees\n".repeat(100);
        final ConnexChannel serverSide = ConnexChannel.forProtocol(
                WaitingCollector.protocol(DispatchMode.ORDERED_OFFLOAD), PacketDirection.TO_ACCEPTOR,
                ReportProtocol.MAX_FRAME_LENGTH);
        final ConnexChannel clientSide = ConnexChannel.forProtocol(
                WaitingCollector.protocol(DispatchMode.EVENT_LOOP), PacketDirection.TO_INITIATOR,
                ReportProtocol.MAX_FRAME_LENGTH);
        try (SecureCollector collector = new SecureCollector(ANY_PORT, new ChannelInitializer<>() {
            @Override
            protected void initChannel(final Channel channel) {
                CompressedChannel.install(serverSide, channel, (connection, compression) ->
                        new WaitingCollector(connection, compression,
                                new Login("north-pier", "secret")::equals, CompressionTest.this.reports::add),
                        CompressionTest.this.failures::add);
            }
        }); SecureStation station = new SecureStation(handover -> null)) {
            for (int run = 1; run <= 300; run++) {
                final CompletableFuture<ReportStored> stored = new CompletableFuture<>();
                final Channel channel = station.open("localhost", collector.port());
                final Connection connection = channel.eventLoop().submit(() -> {
                    final Connection installed = CompressedChannel.install(clientSide, channel,
                            (established, compression) -> new WaitingStation(established, compression, text, stored),
                            this.failures::add);
                    channel.config().setAutoRead(true);
                    return installed;
                }).get(5, TimeUnit.SECONDS);
                connection.send(new Login("north-pier", "secret"));
                assertThat(stored).as("run %d, failures %s", run, this.failures)
                        .succeedsWithin(5, TimeUnit.SECONDS).isEqualTo(new ReportStored(text.length()));
                assertThat(this.reports.poll(5, TimeUnit.SECONDS)).isEqualTo(new Report(text));
                connection.close();
            }
        }
        assertThat(this.failures).isEmpty();
    }

    @Test
    void aPacketBeyondTheLimitIsReportedByItsPlace() throws Exception {
        final ConnexChannel clientSide = ConnexChannel.forProtocol(ReportProtocol.create(),
                PacketDirection.TO_INITIATOR, ReportProtocol.MAX_FRAME_LENGTH);
        final EmbeddedChannel channel = new EmbeddedChannel();
        final Connection connection = CompressedChannel.install(clientSide, channel, (established, compression) ->
                new ReportStation(established, compression, "", new CompletableFuture<>()), this.failures::add);
        connection.enterPhase(ReportProtocol.REPORTS);
        channel.pipeline().get(CompressionHandler.class).begin();
        assertThatThrownBy(() -> connection.send(new Report("x".repeat(70_000))))
                .hasMessage("A payload of 70004 bytes is longer than the 65536 bytes this connection carries in one "
                        + "packet.")
                .satisfies(channel.pipeline()::fireExceptionCaught);
        assertThat(this.failures.poll()).startsWith("java.lang.IllegalArgumentException at ")
                .contains("CompressionStage.compress(");
        assertThat(channel.isOpen()).isFalse();
    }

    @Test
    void aSecondLoginOfAConnectionIsNotChecked() {
        final CompressionHandler compression = new CompressionHandler();
        final EmbeddedChannel channel = new EmbeddedChannel(compression);
        final List<String> calls = new ArrayList<>();
        final Connection connection = (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, arguments) -> {
                    calls.add(method.getName());
                    return null;
                });
        final List<Login> checked = new ArrayList<>();
        for (final LoginListener collector : List.of(
                new ReportCollector(connection, compression, checked::add, this.reports::add),
                new WaitingCollector(connection, compression, checked::add, this.reports::add))) {
            collector.onLogin(new Login("north-pier", "secret"));
            collector.onLogin(new Login("south-pier", "secret"));
        }
        assertThat(checked).extracting(Login::station).containsExactly("north-pier", "north-pier");
        assertThat(calls).containsExactly("send", "enterPhase", "requestPhase", "send");
        channel.finishAndReleaseAll();
    }

    // @start region="compress-packets-check"
    @Test
    void aLongReportGetsSmaller() {
        String text = "12:00 -12.5 degrees\n".repeat(200);
        EmbeddedChannel channel = new EmbeddedChannel(new CompressionHandler());
        channel.pipeline().get(CompressionHandler.class).begin();

        channel.writeOutbound(Unpooled.copiedBuffer(text, UTF_8));
        ByteBuf frame = channel.readOutbound();
        assertThat(frame.readableBytes()).isLessThan(100);

        channel.writeInbound(frame);
        ByteBuf packet = channel.readInbound();
        assertThat(packet.toString(UTF_8)).isEqualTo(text);
        packet.release();
        channel.finishAndReleaseAll();
    }
    // @end

    @Test
    void theLargestPacketFitsIntoAFrameEvenIfItCannotBeCompressed() {
        final byte[] noise = new byte[ReportProtocol.MAX_PACKET_LENGTH];
        new Random(1).nextBytes(noise);
        final ByteBuf frame = stage(ReportProtocol.THRESHOLD).compress(Unpooled.wrappedBuffer(noise));
        assertThat(frame.readableBytes()).isGreaterThan(noise.length)
                .isLessThanOrEqualTo(ReportProtocol.MAX_FRAME_LENGTH);
        assertThat(ReportProtocol.MAX_FRAME_LENGTH).isEqualTo(65_827);
        frame.release();
    }

    @Test
    void aRefusedFrameClosesTheConnection() {
        final EmbeddedChannel channel = new EmbeddedChannel(new CompressionHandler());
        channel.pipeline().get(CompressionHandler.class).begin();
        final ByteBuf frame = stage(100).compress(Unpooled.wrappedBuffer(new byte[200]));
        assertThatThrownBy(() -> channel.writeInbound(frame)).hasMessageContaining("AC3002")
                .hasMessageContaining("The peer compressed a frame declaring 200 bytes, and this connection compresses "
                        + "from 256 bytes upwards");
        assertThat(channel.isOpen()).isFalse();
        assertThat(channel.inboundMessages()).isEmpty();
    }

    @Test
    void whatTheStageRefuses() {
        final CompressionStage stage = stage(256);
        assertThatThrownBy(() -> stage.decompress(frame(2_000_000, new byte[40]))).hasMessageContaining("AC3000")
                .hasMessageContaining("The peer sent a frame declaring 2000000 bytes of packet, and this connection "
                        + "accepts 65536 at most.");
        assertThatThrownBy(() -> stage.decompress(frame(4096, Zstd.compress(new byte[4000]))))
                .hasMessageContaining("AC3001")
                .hasMessageContaining("The peer declared 4096 bytes and sent a payload that decompresses to 4000.");
        assertThatThrownBy(() -> stage.decompress(frame(0, new byte[300]))).hasMessageContaining("AC3002");
        assertThatThrownBy(() -> stage.decompress(frame(300, new byte[] {1, 2, 3, 4})))
                .hasMessageContaining("AC3003")
                .hasMessageContaining("The peer marked a frame compressed and sent 4 bytes that are not a Zstandard "
                        + "payload.");
        assertThatThrownBy(() -> stage.compress(Unpooled.wrappedBuffer(new byte[70_000])))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("A payload of 70000 bytes is longer than the 65536 bytes this connection carries in one "
                        + "packet.");
        assertThatThrownBy(() -> new CompressionStage(256, CompressionStage.LARGEST_UNCOMPRESSED_LENGTH + 1))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(CompressionStage.LARGEST_UNCOMPRESSED_LENGTH).isEqualTo(2_088_988);
    }

    private static CompressionStage stage(final int threshold) {
        return new CompressionStage(threshold, ReportProtocol.MAX_PACKET_LENGTH);
    }

    private static ByteBuf frame(final int declared, final byte[] payload) {
        final ByteBuf frame = Unpooled.buffer();
        PacketBuffer.wrapping(frame).writeVarInt(declared);
        return frame.writeBytes(payload);
    }
}
