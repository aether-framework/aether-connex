package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;

/** Reads and writes a {@link Reading} in the bytes of version 1, which had no sensor. */
// @start region="older-version-reading-codec"
public final class ReadingOfVersion1 implements Codec<Reading> {

    @Override
    public Reading decode(PacketBuffer in) {
        return new Reading(in.readVarInt(), in.readVarIntZigZag(), "main");
    }

    @Override
    public void encode(PacketBuffer out, Reading reading) {
        out.writeVarInt(reading.number());
        out.writeVarIntZigZag(reading.tenthsOfDegree());
    }
}
// @end
