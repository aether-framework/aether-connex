package de.splatgames.aether.connex.migration.datafixers.docs;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** A measurement in version 2: version 1 had no name of the sensor. */
public record Reading(int number, int tenthsOfDegree, String sensor)
        implements Packet<ReadingListener> {

    public static final Codec<Reading> CODEC = Codec.decoding(Reading.class,
            in -> new Reading(in.readVarInt(), in.readVarIntZigZag(), in.readString(32)));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
        out.writeString(this.sensor);
    }

    @Override
    public void handle(ReadingListener listener) {
        listener.onReading(this);
    }
}
