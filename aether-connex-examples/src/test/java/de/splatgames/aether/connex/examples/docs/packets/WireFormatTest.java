package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WireFormatTest {

    @Test
    void theLoginIsTheseBytes() throws Exception {
        final Protocol protocol = Samples.protocol(0, Login.class, LoginListener.class, Login.CODEC);
        try (Samples.End station = Samples.initiator(protocol, 1024)) {
            assertThat(station.sent(new Login("north-pier", "secret")))
                    .isEqualTo(Samples.bytesIn("login-frame.txt"));
        }
    }

    @Test
    void framesAreFoundHoweverTheReadsAreCut() throws Exception {
        final Protocol protocol = Samples.protocol(1, Reading.class, ReadingListener.class, Reading.CODEC);
        try (Samples.End station = Samples.initiator(protocol, 1024)) {
            assertThat(station.sent(new Reading(1, -125))).isEqualTo("04 01 01 f9 01");
            assertThat(station.sent(new Reading(2, -124))).isEqualTo("04 01 02 f7 01");
        }
        final List<String> events = new ArrayList<>();
        final ReadingListener listener = reading -> events.add("reading " + reading.number());
        final StringBuilder table = new StringBuilder("bytes of one read               the listener gets\n");
        try (Samples.End collector = Samples.acceptor(protocol, 1024, listener, events)) {
            for (final String read : List.of("04 01 01", "f9 01", "04 01 01 f9 01 04 01 02 f7 01", "04", "01",
                    "01 f9 01 04 01", "02 f7 01")) {
                table.append(String.format("%-31s %s%n", read, collector.read(read)));
            }
        }
        assertThat(table.toString().replace(System.lineSeparator(), "\n")).isEqualTo(Samples.text("reads.txt"));
    }

    @Test
    void theFieldsOfAPacketCanBePrinted() {
        assertThat(bodyOf(new Reading(1, -125))).isEqualTo("01f901");
    }

    // @start region="what-goes-over-the-wire-print"
    static String bodyOf(Reading reading) {
        ByteBuf bytes = Unpooled.buffer();
        Reading.CODEC.encode(PacketBuffer.wrapping(bytes), reading);
        return ByteBufUtil.hexDump(bytes);
    }
    // @end
}
