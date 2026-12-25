package de.splatgames.aether.connex.examples.docs.packets.annotated;

import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PacketDirection;

/** The packet whose codec the annotation processor writes. */
// @start region="choose-how-to-declare-packets-annotated"
@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record SensorReport(
        @Wire(Wire.Encoding.VAR_INT) int number,
        @Wire(Wire.Encoding.VAR_INT_ZIG_ZAG) int tenthsOfDegree,
        @Wire.Text(maxBytes = 16) String sensor)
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
