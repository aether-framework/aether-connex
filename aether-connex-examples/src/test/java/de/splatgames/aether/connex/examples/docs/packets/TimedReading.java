package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

/** A temperature and the time of its measurement. */
// @start region="choose-an-encoding-for-numbers-time"
public record TimedReading(Instant measuredAt, int tenthsOfDegree)
        implements Packet<TimedReadingListener> {

    public static final Codec<TimedReading> CODEC =
            Codec.decoding(TimedReading.class, in -> new TimedReading(
                    Instant.ofEpochMilli(in.readVarLong()),
                    in.readVarIntZigZag()));

    public TimedReading {
        measuredAt = measuredAt.truncatedTo(ChronoUnit.MILLIS);
    }

    @Override
    public void write(PacketBuffer out) {
        out.writeVarLong(this.measuredAt.toEpochMilli());
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(TimedReadingListener listener) {
        listener.onTimedReading(this);
    }
}
// @end
