package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** A sign of life, sent by both ends. It has no content. */
// @start region="detect-a-silent-peer-packet"
public record StillHere() implements Packet<StillHereListener> {

    public static final Codec<StillHere> CODEC =
            Codec.decoding(StillHere.class, in -> new StillHere());

    @Override
    public void write(PacketBuffer out) {
        // The packet id says everything.
    }

    @Override
    public void handle(StillHereListener listener) {
        listener.onStillHere(this);
    }
}
// @end
