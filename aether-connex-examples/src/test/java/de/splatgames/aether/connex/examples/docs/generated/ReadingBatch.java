package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.annotation.Element;
import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Several measurements in one packet. */
// @start region="generate-lists-with-limits-packet"
@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record ReadingBatch(
        @Element(maxElements = 60, of = Wire.Encoding.VAR_INT_ZIG_ZAG)
        List<Integer> tenthsOfDegree,
        @Element.Texts(maxElements = 5, maxBytes = 100)
        List<String> warnings)
        implements Packet<ReportingListener> {

    public ReadingBatch {
        tenthsOfDegree = List.copyOf(tenthsOfDegree);
        warnings = List.copyOf(warnings);
        if (tenthsOfDegree.size() > 60 || warnings.size() > 5) {
            throw new IllegalArgumentException("too much for one packet");
        }
        for (String warning : warnings) {
            if (warning.getBytes(StandardCharsets.UTF_8).length > 100) {
                throw new IllegalArgumentException("warning too long");
            }
        }
    }
// @end

    // @start region="generate-lists-with-limits-write"
    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.tenthsOfDegree.size());
        for (int value : this.tenthsOfDegree) {
            out.writeVarIntZigZag(value);
        }
        out.writeVarInt(this.warnings.size());
        for (String warning : this.warnings) {
            out.writeString(warning);
        }
    }
    // @end

    @Override
    public void handle(ReportingListener listener) {
        listener.onBatch(this);
    }
}
