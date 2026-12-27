package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** A measurement in version 2: version 1 had no name of the sensor. */
// @start region="older-version-reading"
public record Reading(int number, int tenthsOfDegree, String sensor)
        implements Packet<ReadingListener> {

    public static final int MAX_SENSOR_BYTES = 32;

    public static final Codec<Reading> CODEC = Codec.decoding(Reading.class,
            in -> new Reading(in.readVarInt(), in.readVarIntZigZag(),
                    in.readString(MAX_SENSOR_BYTES)));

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
// @end
