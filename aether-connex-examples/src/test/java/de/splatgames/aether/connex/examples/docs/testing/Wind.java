package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** A packet with a mistake: it writes its fields in another order than it reads them. */
// @start region="test-a-codec-with-generated-values-wrong"
public record Wind(int degrees, int speed) implements Packet<WindListener> {

    public static final Codec<Wind> CODEC = Codec.decoding(Wind.class,
            in -> new Wind(in.readVarInt(), in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.speed);
        out.writeVarInt(this.degrees);
    }

    @Override
    public void handle(WindListener listener) {
        listener.onWind(this);
    }
}
// @end
