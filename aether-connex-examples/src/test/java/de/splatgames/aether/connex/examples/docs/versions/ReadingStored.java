package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** The answer to a reading in version 2: version 1 had only the number. */
public record ReadingStored(int number, int secondsUntilNext)
        implements Packet<ReadingAnswerListener> {

    public static final Codec<ReadingStored> CODEC =
            Codec.decoding(ReadingStored.class,
                    in -> new ReadingStored(in.readVarInt(), in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarInt(this.secondsUntilNext);
    }

    @Override
    public void handle(ReadingAnswerListener listener) {
        listener.onReadingStored(this);
    }
}
