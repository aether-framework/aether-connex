package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WindReadingTest {

    // @start region="write-a-packet-and-its-codec-test"
    @Test
    void bothHalvesOfTheCodecMatch() {
        CodecProperties.checkAll(WindReading.CODEC, random ->
                new WindReading(random.nextInt(2_000_000),
                        random.nextInt(1_000), "mast-" + random.nextInt(100)));
    }
    // @end

    // @start region="write-a-packet-and-its-codec-arrives"
    @Test
    void aWindReadingArrives() throws Exception {
        BlockingQueue<WindReading> arrived = new LinkedBlockingQueue<>();
        var protocol = WindProtocol.create();
        var anyPort = new InetSocketAddress(
                InetAddress.getLoopbackAddress(), 0);
        WindListener collector = arrived::add;
        WindListener station = packet -> { };
        try (var server = Connex.server(protocol, anyPort,
                WindProtocol.MAX_FRAME_LENGTH, (phase, opened) -> collector)) {
            Connection connection = Connex.client(protocol,
                    server.localAddress(), WindProtocol.MAX_FRAME_LENGTH,
                    (phase, opened) -> station);
            try {
                connection.send(new WindReading(7, 125, "mast"));
                assertThat(arrived.poll(5, TimeUnit.SECONDS))
                        .isEqualTo(new WindReading(7, 125, "mast"));
            } finally {
                connection.close();
            }
        }
    }
    // @end

    @Test
    void aSensorNameThatIsTooLongIsRefusedBeforeItIsSent() {
        assertThatThrownBy(() -> new WindReading(7, 125, "a-very-long-mast-"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void whatTheReaderMakesOfAWriteThatDoesNotMatch() throws Exception {
        final String table = "write puts out                     the reader gets\n"
                + row("number, speed, sensor", out -> {
                    out.writeVarInt(7);
                    out.writeVarInt(125);
                    out.writeString("mast");
                })
                + row("speed, number, sensor", out -> {
                    out.writeVarInt(125);
                    out.writeVarInt(7);
                    out.writeString("mast");
                })
                + row("number, speed", out -> {
                    out.writeVarInt(7);
                    out.writeVarInt(125);
                })
                + row("number, speed, sensor, one more", out -> {
                    out.writeVarInt(7);
                    out.writeVarInt(125);
                    out.writeString("mast");
                    out.writeVarInt(1);
                });
        assertThat(table).isEqualTo(Samples.text("mismatch.txt"));
    }

    private static String row(final String written, final Consumer<PacketBuffer> write) {
        final ByteBuf frame = Unpooled.buffer();
        final PacketBuffer out = PacketBuffer.wrapping(frame);
        out.writeVarInt(2);
        write.accept(out);
        final String payload = ByteBufUtil.hexDump(frame);
        final List<String> events = new ArrayList<>();
        try (Samples.End end = Samples.acceptor(WindProtocol.create(), 1024,
                (WindListener) packet -> events.add(packet.toString()), events)) {
            return String.format("%-34s %s\n", written,
                    end.read(String.format("%02x", payload.length() / 2) + payload));
        }
    }
}
