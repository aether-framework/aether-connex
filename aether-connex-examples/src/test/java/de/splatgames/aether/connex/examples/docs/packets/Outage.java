package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import de.splatgames.aether.connex.api.codec.Codec;

/** The sensor does not work, and why. */
public record Outage(String reason) implements Measurement, Writable {

    public static final Codec<Outage> CODEC = Codec.decoding(Outage.class,
            in -> new Outage(in.readString(64)));

    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.reason);
    }

    @Override
    public Kind kind() {
        return Kind.OUTAGE;
    }
}
