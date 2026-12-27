package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The first packet of every station, in every version of the protocol: the newest version it speaks. */
// @start region="agree-version-hello"
public record Hello(int version) implements Packet<HelloListener> {

    public static final Codec<Hello> CODEC = Codec.decoding(Hello.class,
            in -> new Hello(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.version);
    }

    @Override
    public void handle(HelloListener listener) {
        listener.onHello(this);
    }
}
// @end
