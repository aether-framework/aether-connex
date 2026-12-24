package de.splatgames.aether.connex.examples.docs.tutorial.part1;

// @start region="tutorial-1-reading-stored"
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

public record ReadingStored(int number)
        implements Packet<ReadingAnswerListener> {

    public static final Codec<ReadingStored> CODEC =
            Codec.decoding(ReadingStored.class,
                    in -> new ReadingStored(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(number);
    }

    @Override
    public void handle(ReadingAnswerListener listener) {
        listener.onReadingStored(this);
    }
}
// @end
