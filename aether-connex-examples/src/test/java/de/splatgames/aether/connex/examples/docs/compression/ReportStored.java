package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The answer to a report: how many characters the collector stored. */
public record ReportStored(int characters) implements Packet<ReportAnswerListener> {

    public static final Codec<ReportStored> CODEC = Codec.decoding(ReportStored.class,
            in -> new ReportStored(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.characters);
    }

    @Override
    public void handle(ReportAnswerListener listener) {
        listener.onReportStored(this);
    }
}
