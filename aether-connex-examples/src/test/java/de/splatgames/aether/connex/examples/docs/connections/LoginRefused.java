package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The last packet to a station that is not let in. */
// @start region="close-and-notice-a-close-refused-packet"
public record LoginRefused(String reason)
        implements Packet<LoginRefusedListener> {

    public static final Codec<LoginRefused> CODEC =
            Codec.decoding(LoginRefused.class,
                    in -> new LoginRefused(in.readString(200)));

    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.reason);
    }

    @Override
    public void handle(LoginRefusedListener listener) {
        listener.onLoginRefused(this);
    }
}
// @end
