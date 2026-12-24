package de.splatgames.aether.connex.examples.docs.station;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The answer of the collector to a reading: the number of the reading it stored. */
// @start region="station-reading-stored"
public record ReadingStored(int number)
        implements Packet<ReadingAnswerListener> {

    public static final Codec<ReadingStored> CODEC =
            Codec.decoding(ReadingStored.class,
                    in -> new ReadingStored(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
    }

    @Override
    public void handle(ReadingAnswerListener listener) {
        listener.onReadingStored(this);
    }
}
// @end
