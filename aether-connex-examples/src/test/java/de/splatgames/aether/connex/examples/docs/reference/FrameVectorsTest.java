package de.splatgames.aether.connex.examples.docs.reference;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.compression.CompressionStage;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/** Speaks to a collector with the bytes of the page "Wire format" only, as a client in another language does. */
class FrameVectorsTest {

    private static final HexFormat HEX = HexFormat.ofDelimiter(" ");
    private static final int THRESHOLD = 64;

    @Test
    void aClientWithoutTheLibraryCanTalkToTheCollector() throws Exception {
        BlockingQueue<Reading> readings = new LinkedBlockingQueue<>();
        List<String> lines = new ArrayList<>();
        try (Connex.Server server = start(readings);
             Socket socket = connect(server)) {
            exchange(lines, socket,
                    "13 00 0a 6e 6f 72 74 68 2d 70 69 65 72 06 73 65 63 72 65 74");
            exchange(lines, socket, "04 01 01 f9 01");
            assertThat(readings.poll(5, TimeUnit.SECONDS)).isEqualTo(new Reading(1, -125));
        }
        Vectors.assertEqualToResource("frames.txt", lines);
    }

    @Test
    void anUnusedByteEndsTheConnection() throws Exception {
        try (Connex.Server server = start(new LinkedBlockingQueue<>());
             Socket socket = connect(server)) {
            socket.getOutputStream().write(HEX.parseHex("04 00 00 00 00"));
            assertThat(socket.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void anEmptyFrameEndsTheConnection() throws Exception {
        try (Connex.Server server = start(new LinkedBlockingQueue<>());
             Socket socket = connect(server)) {
            socket.getOutputStream().write(0);
            assertThat(socket.getInputStream().read()).isEqualTo(-1);
        }
    }

    @Test
    void aShortPacketStaysAsItIsAndALongOneIsCompressed() throws Exception {
        CompressionStage stage = new CompressionStage(THRESHOLD, 65_536);
        String large = "64 28 b5 2f fd 20 64 45 00 00 10 61 61 01 00 3f 01 2c";
        String small = "01 01 f9 01";
        assertThat(bytes(stage.decompress(Unpooled.wrappedBuffer(HEX.parseHex(large)))))
                .isEqualTo("a".repeat(100).getBytes(StandardCharsets.US_ASCII));
        String kept = HEX.formatHex(bytes(stage.compress(Unpooled.wrappedBuffer(HEX.parseHex(small)))));
        Vectors.assertEqualToResource("compressed.txt", List.of(
                "packet         100 bytes, each 61",
                "frame content  " + large,
                "packet         " + small,
                "frame content  " + kept));
    }

    private static Connex.Server start(BlockingQueue<Reading> readings) throws IOException {
        return Connex.server(StationProtocol.create(),
                new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Collector(connection, new Login("north-pier", "secret")::equals,
                        readings::add));
    }

    private static Socket connect(Connex.Server server) throws IOException {
        Socket socket = new Socket(server.localAddress().getAddress(), server.localAddress().getPort());
        socket.setSoTimeout(5_000);
        return socket;
    }

    private static void exchange(List<String> lines, Socket socket, String frame) throws IOException {
        socket.getOutputStream().write(HEX.parseHex(frame));
        lines.add("station    " + frame);
        int length = socket.getInputStream().read();
        lines.add("collector  " + HEX.toHexDigits((byte) length) + " "
                + HEX.formatHex(socket.getInputStream().readNBytes(length)));
    }

    private static byte[] bytes(ByteBuf buffer) {
        try {
            return ByteBufUtil.getBytes(buffer);
        } finally {
            buffer.release();
        }
    }
}
