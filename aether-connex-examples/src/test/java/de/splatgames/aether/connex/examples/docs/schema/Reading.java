package de.splatgames.aether.connex.examples.docs.schema;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;

/** One measurement. */
// @start region="generate-code-from-a-schema-file-record"
public record Reading(
        int number,
        int tenthsOfDegree)
        implements Packet<StationListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(StationListener listener) {
        listener.onReading(this);
    }
}
// @end
