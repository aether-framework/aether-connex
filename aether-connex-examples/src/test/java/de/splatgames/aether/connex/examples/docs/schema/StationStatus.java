package de.splatgames.aether.connex.examples.docs.schema;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;

/** What a station says about itself. */
// @start region="generate-code-from-a-schema-file-status"
public record StationStatus(
        int readingsSent,
        boolean doorOpen,
        Power power,
        String remark)
        implements Packet<StationListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.readingsSent);
        out.writeBoolean(this.doorOpen);
        out.writeEnum(this.power);
        out.writeString(this.remark);
    }

    @Override
    public void handle(StationListener listener) {
        listener.onStatus(this);
    }
}
// @end
