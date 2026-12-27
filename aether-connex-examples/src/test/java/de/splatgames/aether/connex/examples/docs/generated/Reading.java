package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PacketDirection;

/** One measurement, with a generated codec. */
// @start region="how-generated-codecs-work-record"
@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record Reading(
        @Wire(Wire.Encoding.VAR_INT) int number,
        @Wire(Wire.Encoding.VAR_INT_ZIG_ZAG) int tenthsOfDegree)
        implements Packet<ReportingListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(ReportingListener listener) {
        listener.onReading(this);
    }
}
// @end
