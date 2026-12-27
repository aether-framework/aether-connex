package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PacketDirection;

/** What a station says about itself. */
// @start region="generate-a-codec-from-a-record-packet"
@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record StationStatus(
        @Wire(Wire.Encoding.VAR_INT) int readingsSent,
        @Wire(Wire.Encoding.VAR_INT) int readingsWaiting,
        @Wire(Wire.Encoding.BOOLEAN) boolean doorOpen,
        @Wire(Wire.Encoding.ENUM_ORDINAL) Power power,
        @Wire.Text(maxBytes = 200) String remark)
        implements Packet<ReportingListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.readingsSent);
        out.writeVarInt(this.readingsWaiting);
        out.writeBoolean(this.doorOpen);
        out.writeEnum(this.power);
        out.writeString(this.remark);
    }

    @Override
    public void handle(ReportingListener listener) {
        listener.onStatus(this);
    }
}
// @end
