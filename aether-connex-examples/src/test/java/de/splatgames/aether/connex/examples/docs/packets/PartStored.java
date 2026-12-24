package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The collector has this part and wants the next one. */
// @start region="send-data-larger-than-a-frame-answer"
public record PartStored(int index) implements Packet<PhotoAnswerListener> {

    public static final Codec<PartStored> CODEC =
            Codec.decoding(PartStored.class,
                    in -> new PartStored(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.index);
    }

    @Override
    public void handle(PhotoAnswerListener listener) {
        listener.onPartStored(this);
    }
}
// @end
