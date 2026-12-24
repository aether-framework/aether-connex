package de.splatgames.aether.connex.examples.docs.schema;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import java.util.List;

/** Several measurements in one packet. */
public record ReadingBatch(
        List<Integer> tenthsOfDegree,
        List<String> warnings)
        implements Packet<StationListener> {

    public ReadingBatch {
        tenthsOfDegree = List.copyOf(tenthsOfDegree);
        warnings = List.copyOf(warnings);
        if (tenthsOfDegree.size() > 60 || warnings.size() > 5) {
            throw new IllegalArgumentException("too much for one packet");
        }
    }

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

    @Override
    public void handle(StationListener listener) {
        listener.onBatch(this);
    }
}
