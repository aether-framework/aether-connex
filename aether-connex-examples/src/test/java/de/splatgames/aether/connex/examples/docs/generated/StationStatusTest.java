package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StationStatusTest {

    // @start region="generate-a-codec-from-a-record-test"
    @Test
    void writeAndTheGeneratedCodecAgree() {
        CodecProperties.checkAll(StationStatusCodec.codec(),
                random -> new StationStatus(
                        random.nextInt(100_000),
                        random.nextInt(100_000),
                        random.nextBoolean(),
                        Power.values()[random.nextInt(3)],
                        "remark " + random.nextInt(1000)));
    }
    // @end

    /** The first two fields change places in the write half. */
    @Test
    void twoSwappedFieldsAreFoundInTheFirstTrial() {
        final Codec<StationStatus> generated = StationStatusCodec.codec();
        final Codec<StationStatus> swapped = new Codec<>() {
            @Override
            public void encode(final PacketBuffer out, final StationStatus status) {
                out.writeVarInt(status.readingsWaiting());
                out.writeVarInt(status.readingsSent());
                out.writeBoolean(status.doorOpen());
                out.writeEnum(status.power());
                out.writeString(status.remark());
            }

            @Override
            public StationStatus decode(final PacketBuffer in) {
                return generated.decode(in);
            }
        };
        assertThatThrownBy(() -> CodecProperties.checkAll(swapped,
                random -> new StationStatus(12, 5, false, Power.SOLAR, "calm")))
                .isInstanceOf(CodecProperties.Falsification.class)
                .hasMessageStartingWith("Codec property ROUND_TRIP falsified on trial 1 of")
                .hasMessageContaining("a decode returned StationStatus[readingsSent=5, readingsWaiting=12,")
                .hasMessageContaining("from an encoding of StationStatus[readingsSent=12, readingsWaiting=5,");
    }

    @Test
    void aRemarkThatIsTooLongIsRefusedByTheReader() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            new StationStatus(1, 0, false, Power.MAINS, "x".repeat(201)).write(buffer);
            assertThatThrownBy(() -> StationStatusCodec.codec().decode(buffer))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessage("AC2003 The peer declared a string of 201 bytes, and this read accepts 200 at most.");
        } finally {
            bytes.release();
        }
    }

    @Test
    void phaseAndDirectionComeFromTheAnnotation() {
        assertThat(StationStatusCodec.phase().name()).isEqualTo("reporting");
        assertThat(StationStatusCodec.direction()).hasToString("TO_ACCEPTOR");
    }
}
