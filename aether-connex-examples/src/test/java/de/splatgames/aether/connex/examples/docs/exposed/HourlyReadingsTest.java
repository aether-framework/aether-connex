package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.ConnexChannel;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.api.registry.PacketRegistry;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.net.Socket;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class HourlyReadingsTest {

    // @start region="untrusted-data-properties"
    @Test
    void everyDayComesBackAsItWasSent() {
        CodecProperties.checkAll(HourlyReadings.CODEC, random ->
                new HourlyReadings("roof", random.ints(random.nextInt(25),
                        -900, 701).boxed().toList()));
    }
    // @end

    // @start region="untrusted-data-hostile"
    @Test
    void hostileBytesAreRefused() {
        // "roof", then 2,097,151 readings announced and none sent
        assertThat(refusal("04726f6f66 ffff7f"))
                .isEqualTo(Diagnostics.ELEMENT_COUNT_EXCEEDS_LIMIT);
        // three readings announced, one sent
        assertThat(refusal("04726f6f66 03 f901"))
                .isEqualTo(Diagnostics.BUFFER_UNDERRUN);
        // a name of 33 bytes announced
        assertThat(refusal("21726f6f66"))
                .isEqualTo(Diagnostics.LENGTH_EXCEEDS_LIMIT);
        // one reading of 70.1 degrees
        assertThat(refusal("04726f6f66 01 fa0a"))
                .isEqualTo(HourlyReadings.IMPOSSIBLE_TEMPERATURE);
    }

    private static DiagnosticCode refusal(String hex) {
        byte[] bytes = HexFormat.of().parseHex(hex.replace(" ", ""));
        PacketBuffer in = PacketBuffer.wrapping(Unpooled.wrappedBuffer(bytes));
        try {
            HourlyReadings.CODEC.decode(in);
            return null;
        } catch (ProtocolViolationException refused) {
            return refused.code();
        }
    }
    // @end

    @Test
    void aTemperatureThatCannotBeIsRefused() {
        assertThatIllegalArgumentException().isThrownBy(() -> new HourlyReadings("roof", List.of(701)));
    }

    @Test
    void bytesBehindTheLastFieldAreRefusedByTheConnection() throws Exception {
        final BlockingQueue<Throwable> failures = new LinkedBlockingQueue<>();
        final PhaseId reporting = PhaseId.of("reporting");
        final Protocol protocol = new PacketRegistry().declarePhase(reporting).declareInitialPhase(reporting)
                .register(reporting, PacketDirection.TO_ACCEPTOR, 1, HourlyReadings.class,
                        HourlyReadingsListener.class, HourlyReadings.CODEC)
                .build();
        final ConnexChannel connex = ConnexChannel.forProtocol(protocol, PacketDirection.TO_ACCEPTOR, 1024);
        final BlockingQueue<HourlyReadings> days = new LinkedBlockingQueue<>();
        try (OwnServer server = new OwnServer(channel -> connex.install(channel,
                (phase, connection) -> (HourlyReadingsListener) days::add), failures::add)) {
            final Connection client = Connex.client(protocol, server.address(), 1024,
                    (phase, connection) -> (HourlyReadingsListener) days::add);
            client.send(new HourlyReadings("roof", List.of(-125)));
            assertThat(days.poll(5, TimeUnit.SECONDS)).isEqualTo(new HourlyReadings("roof", List.of(-125)));
            client.close();
            try (Socket peer = new Socket(server.address().getAddress(), server.address().getPort())) {
                // id 1, "roof", no readings, and one byte more
                peer.getOutputStream().write(HexFormat.of().parseHex("0801" + "04726f6f66" + "00" + "2a"));
                peer.setSoTimeout(5_000);
                assertThat(peer.getInputStream().read()).isEqualTo(-1);
            }
            assertThat(failures.poll(5, TimeUnit.SECONDS)).isInstanceOfSatisfying(ProtocolViolationException.class,
                    refused -> assertThat(refused.code())
                            .isEqualTo(Diagnostics.PACKET_TRAILING_BYTES_AFTER_BODY));
        }
    }
}
