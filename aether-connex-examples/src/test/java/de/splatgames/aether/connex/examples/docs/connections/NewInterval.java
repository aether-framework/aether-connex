package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** Tells a station to send its readings at another interval. */
// @start region="send-to-many-connections-packet"
public record NewInterval(int secondsBetweenReadings)
        implements Packet<NewIntervalListener> {

    public static final Codec<NewInterval> CODEC =
            Codec.decoding(NewInterval.class,
                    in -> new NewInterval(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.secondsBetweenReadings);
    }

    @Override
    public void handle(NewIntervalListener listener) {
        listener.onNewInterval(this);
    }
}
// @end
