package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The answer to {@link Hello}: the version that both ends use from here on, or 0 if there is none. */
public record Welcome(int version) implements Packet<WelcomeListener> {

    public static final Codec<Welcome> CODEC = Codec.decoding(Welcome.class,
            in -> new Welcome(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.version);
    }

    @Override
    public void handle(WelcomeListener listener) {
        listener.onWelcome(this);
    }
}
