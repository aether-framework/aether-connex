package de.splatgames.aether.connex.examples.docs.packets.schema;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;

/** The packet whose codec comes from a schema file. */
// @start region="choose-how-to-declare-packets-schema"
public record SensorReport(int number, int tenthsOfDegree, String sensor)
        implements Packet<SensorListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
        out.writeString(this.sensor);
    }

    @Override
    public void handle(SensorListener listener) {
        listener.onReport(this);
    }
}
// @end
