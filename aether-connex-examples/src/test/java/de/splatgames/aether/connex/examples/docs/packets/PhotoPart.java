package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** One part of a photo: its position, whether it is the last one, and the bytes. */
// @start region="send-data-larger-than-a-frame-part"
public record PhotoPart(int index, boolean last, byte[] data)
        implements Packet<PhotoListener> {

    public static final int MAX_BYTES = 1000;

    public static final Codec<PhotoPart> CODEC =
            Codec.decoding(PhotoPart.class, in -> new PhotoPart(
                    in.readVarInt(), in.readBoolean(),
                    in.readByteArray(MAX_BYTES)));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.index);
        out.writeBoolean(this.last);
        out.writeByteArray(this.data);
    }

    @Override
    public void handle(PhotoListener listener) {
        listener.onPhotoPart(this);
    }
}
// @end
