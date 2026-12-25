package de.splatgames.aether.connex.examples.docs.start;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/** Plays the station byte by byte, so that every line of the shown conversation is what the wire carries. */
class ConversationBytesTest {

    private static final HexFormat HEX = HexFormat.ofDelimiter(" ");

    @Test
    void theBytesAreTheConversation() throws Exception {
        final List<Reading> stored = new CopyOnWriteArrayList<>();
        final InetSocketAddress anyPort = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
        try (Connex.Server server = Connex.server(StationProtocol.create(), anyPort, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new Collector(connection,
                        login -> login.equals(new Login("north-pier", "secret")), stored::add));
                Socket station = new Socket()) {
            station.connect(server.localAddress(), 5000);
            station.setSoTimeout(5000);
            for (final String line : conversation()) {
                final byte[] frame = HEX.parseHex(line.substring(18));
                if (line.startsWith("station sends")) {
                    station.getOutputStream().write(frame);
                } else {
                    assertThat(station.getInputStream().readNBytes(frame.length)).as(line).isEqualTo(frame);
                }
            }
            assertThat(stored).containsExactly(new Reading(1, -125));
        }
    }

    private static List<String> conversation() throws IOException {
        try (InputStream in = ConversationBytesTest.class.getResourceAsStream("conversation.txt")) {
            assertThat(in).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }
}
