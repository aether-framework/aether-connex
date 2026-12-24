package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class ObservationTest {

    private static final SensorInfo MAST =
            new SensorInfo(3, "mast", new Position(54_177_000, 7_893_000));

    @Test
    void anObservationIsTheseBytes() throws Exception {
        final ByteBuf bytes = Unpooled.buffer();
        new Observation(MAST, new Wind(125, 270)).write(PacketBuffer.wrapping(bytes));
        assertThat(Samples.spaced(ByteBufUtil.hexDump(bytes))).isEqualTo(Samples.bytesIn("observation-body.txt"));
    }

    // @start region="send-nested-and-alternative-values-test"
    @Test
    void everyKindOfMeasurementComesBack() {
        CodecProperties.checkAll(Observation.CODEC, random -> new Observation(
                new SensorInfo(random.nextInt(100), "mast",
                        new Position(random.nextInt(), random.nextInt())),
                switch (random.nextInt(3)) {
                    case 0 -> new Temperature(random.nextInt(-600, 600));
                    case 1 -> new Wind(random.nextInt(900), random.nextInt(360));
                    default -> new Outage("cable " + random.nextInt(9));
                }));
    }
    // @end

    @Test
    void aNestedObjectWithFiveFieldsComesBack() {
        CodecProperties.checkAll(SensorDetails.CODEC, random -> new SensorDetails(random.nextInt(100), "mast",
                random.nextInt(5_000), random.nextBoolean(), new Position(random.nextInt(), random.nextInt())));
    }

    @Test
    void anUnknownKindIsRefused() throws Exception {
        final ByteBuf bytes = Unpooled.buffer();
        SensorInfo.CODEC.encode(PacketBuffer.wrapping(bytes), MAST);
        bytes.writeByte(3);
        assertThat(catchThrowableOfType(ProtocolViolationException.class,
                () -> Observation.CODEC.decode(PacketBuffer.wrapping(bytes))).getMessage() + "\n")
                .isEqualTo(Samples.text("unknown-kind.txt"));
    }
}
