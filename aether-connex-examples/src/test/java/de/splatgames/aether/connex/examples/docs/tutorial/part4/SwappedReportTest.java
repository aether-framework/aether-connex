package de.splatgames.aether.connex.examples.docs.tutorial.part4;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** What the page says about a {@code write} with the first two values swapped. */
class SwappedReportTest {

    @Test
    void twoSwappedValuesAreFound() {
        final Codec<Report> swapped = new Codec<>() {
            @Override
            public void encode(final PacketBuffer out, final Report report) {
                out.writeVarInt(report.tenthsOfDegree().size());
                out.writeVarInt(report.firstNumber());
                for (final int tenths : report.tenthsOfDegree()) {
                    out.writeVarIntZigZag(tenths);
                }
            }

            @Override
            public Report decode(final PacketBuffer in) {
                return ReportCodec.codec().decode(in);
            }
        };
        assertThatThrownBy(() -> CodecProperties.checkAll(swapped, random -> {
            final List<Integer> temperatures = new ArrayList<>();
            final int count = random.nextInt(Report.MAX_READINGS + 1);
            for (int i = 0; i < count; i++) {
                temperatures.add(random.nextInt(-500, 501));
            }
            return new Report(random.nextInt(1000), temperatures);
        })).isInstanceOf(CodecProperties.Falsification.class)
                .hasMessageStartingWith("Codec property ROUND_TRIP falsified on trial 1 of 1000.");
    }
}
