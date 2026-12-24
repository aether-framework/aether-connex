package de.splatgames.aether.connex.examples.docs.station;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** One measurement: its number, counted by the station, and the temperature in tenths of a degree Celsius. */
// @start region="station-reading"
public record Reading(int number, int tenthsOfDegree)
        implements Packet<ReadingListener> {

    public static final Codec<Reading> CODEC = Codec.decoding(Reading.class,
            in -> new Reading(in.readVarInt(), in.readVarIntZigZag()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(ReadingListener listener) {
        listener.onReading(this);
    }
}
// @end
