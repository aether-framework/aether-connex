package de.splatgames.aether.connex.examples.docs.compression;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The report of a whole day, as text of at most 60,000 bytes. */
public record Report(String text) implements Packet<ReportListener> {

    public static final Codec<Report> CODEC = Codec.decoding(Report.class,
            in -> new Report(in.readString(60_000)));

    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.text);
    }

    @Override
    public void handle(ReportListener listener) {
        listener.onReport(this);
    }
}
