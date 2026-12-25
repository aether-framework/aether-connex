package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class LimitsTest {

    private static final Reading WIDEST = new Reading(2_097_151, -1_048_576);

    @Test
    void theLargestLoginHas196Bytes() {
        final Protocol protocol = Samples.protocol(0, Login.class, LoginListener.class, Login.CODEC);
        try (Samples.End station = Samples.initiator(protocol, 1024)) {
            assertThat(Samples.bytes(station.sent(new Login("x".repeat(64), "x".repeat(128)))))
                    .hasSize(2 + 196).startsWith(0xc4, 0x01);
        }
    }

    // @start region="choose-limits-test"
    @Test
    void theLargestBatchFitsIntoAFrame() {
        ReadingBatch largest = new ReadingBatch(Collections.nCopies(
                ReadingBatch.MAX_READINGS, new Reading(2_097_151, -1_048_576)));
        ByteBuf bytes = Unpooled.buffer();
        largest.write(PacketBuffer.wrapping(bytes));
        int packetId = 1;
        assertThat(packetId + bytes.readableBytes())
                .isLessThanOrEqualTo(StationProtocol.MAX_FRAME_LENGTH);
    }
    // @end

    @Test
    void bothEndsMustAllowTheFrame() throws Exception {
        final Protocol protocol =
                Samples.protocol(4, ReadingBatch.class, BatchListener.class, ReadingBatch.CODEC);
        final ReadingBatch largest = new ReadingBatch(Collections.nCopies(150, WIDEST));
        final List<Throwable> refusedByTheReader = new ArrayList<>();
        try (Samples.End small = Samples.initiator(protocol, 512);
             Samples.End large = Samples.initiator(protocol, 1024);
             Samples.End reader = Samples.acceptor(protocol, 512, (BatchListener) batch -> { },
                     new ArrayList<>(), refusedByTheReader)) {
            final String sender = catchThrowableOfType(IllegalArgumentException.class,
                    () -> small.connection.send(largest)).getMessage();
            final String frame = large.sent(largest);
            assertThat(Samples.bytes(frame)).hasSize(2 + 903);
            assertThat(reader.read(frame)).isEqualTo("closed with AC2011");
            assertThat(sender + "\n").isEqualTo(Samples.text("frame-too-long-sender.txt"));
            assertThat(refusedByTheReader.getFirst().getMessage() + "\n")
                    .isEqualTo(Samples.text("frame-too-long-reader.txt"));
        }
    }
}
