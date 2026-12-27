package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;

/** Reads and writes a {@link ReadingStored} in the bytes of version 1, which had only the number. */
// @start region="older-version-answer-codec"
public final class ReadingStoredOfVersion1 implements Codec<ReadingStored> {

    @Override
    public ReadingStored decode(PacketBuffer in) {
        return new ReadingStored(in.readVarInt(), 60);
    }

    @Override
    public void encode(PacketBuffer out, ReadingStored answer) {
        out.writeVarInt(answer.number());
    }
}
// @end
