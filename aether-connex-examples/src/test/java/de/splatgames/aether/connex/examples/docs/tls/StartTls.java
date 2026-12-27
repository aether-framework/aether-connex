package de.splatgames.aether.connex.examples.docs.tls;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The first packet of a station, in the clear: the version it speaks. */
public record StartTls(int version) implements Packet<StartTlsListener> {

    public static final Codec<StartTls> CODEC = Codec.decoding(StartTls.class,
            in -> new StartTls(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.version);
    }

    @Override
    public void handle(StartTlsListener listener) {
        listener.onStartTls(this);
    }
}
