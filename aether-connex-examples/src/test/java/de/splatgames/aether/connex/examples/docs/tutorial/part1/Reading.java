package de.splatgames.aether.connex.examples.docs.tutorial.part1;

// @start region="tutorial-1-reading"
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

public record Reading(int number, int tenthsOfDegree)
        implements Packet<ReadingListener> {

    public static final Codec<Reading> CODEC = Codec.decoding(Reading.class,
            in -> new Reading(in.readVarInt(), in.readVarIntZigZag()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(number);
        out.writeVarIntZigZag(tenthsOfDegree);
    }

    @Override
    public void handle(ReadingListener listener) {
        listener.onReading(this);
    }
}
// @end
