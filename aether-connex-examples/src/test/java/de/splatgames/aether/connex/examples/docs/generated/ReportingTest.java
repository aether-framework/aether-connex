package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.random.RandomGenerator;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ReportingTest {

    private static final InetSocketAddress ANY_PORT = new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    @Test
    void onlyTheStatusWithTheOpenDoorIsReported() throws Exception {
        final BlockingQueue<StationStatus> alarms = new LinkedBlockingQueue<>();
        final Protocol protocol = ReportingProtocol.create();
        try (Connex.Server server = Connex.server(protocol, ANY_PORT, ReportingProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> new OpenDoors(alarms::add))) {
            final Connection connection = Connex.client(protocol, server.localAddress(),
                    ReportingProtocol.MAX_FRAME_LENGTH, (phase, established) -> new PacketListener() {
                    });
            try {
                // @start region="handle-only-some-packets-check"
                connection.send(new Reading(1, -125));
                connection.send(new StationStatus(1, 0, false, Power.SOLAR, "calm"));
                connection.send(new StationStatus(2, 0, true, Power.SOLAR, "storm"));

                assertThat(alarms.poll(5, TimeUnit.SECONDS).remark())
                        .isEqualTo("storm");
                // @end
                assertThat(alarms).isEmpty();
            } finally {
                connection.close();
            }
        }
    }

    // @start region="generate-lists-with-limits-test"
    @Test
    void writeAndTheGeneratedCodecAgree() {
        CodecProperties.checkAll(ReadingBatchCodec.codec(),
                random -> new ReadingBatch(
                        random.ints(random.nextInt(61), -500, 500)
                                .boxed().toList(),
                        random.ints(random.nextInt(6), 0, 1000)
                                .mapToObj(n -> "warning " + n).toList()));
    }
    // @end

    @Test
    void aSixthWarningIsRefusedBeforeItIsRead() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            buffer.writeVarInt(0);
            buffer.writeVarInt(6);
            assertThatThrownBy(() -> ReadingBatchCodec.codec().decode(buffer))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessage("AC2007 Component warnings of " + ReadingBatch.class.getName()
                            + " accepts at most 5 elements, but 6 were announced.");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aBatchThatIsTooLongIsRefusedWhereItIsBuilt() {
        assertThatThrownBy(() -> new ReadingBatch(RandomGenerator.getDefault().ints(61).boxed().toList(), List.of()))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new ReadingBatch(List.of(), List.of("w".repeat(101))))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("warning too long");
    }
}
