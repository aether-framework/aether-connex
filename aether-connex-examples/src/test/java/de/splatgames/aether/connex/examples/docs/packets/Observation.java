package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.CodecCombinators.UnionCase;

import java.util.Map;

/** A sensor and what it measured, whatever kind that is. */
// @start region="send-nested-and-alternative-values-packet"
public record Observation(SensorInfo sensor, Measurement measurement)
        implements Packet<ObservationListener> {

    private static final Codec<Measurement> MEASUREMENT =
            CodecCombinators.union(Measurement.Kind.class, Measurement::kind,
                    Map.of(Measurement.Kind.TEMPERATURE,
                            new UnionCase<>(Temperature.class, CodecCombinators
                                    .declaring(Temperature.CODEC, 1)),
                            Measurement.Kind.WIND,
                            new UnionCase<>(Wind.class, Wind.CODEC),
                            Measurement.Kind.OUTAGE,
                            new UnionCase<>(Outage.class, CodecCombinators
                                    .declaring(Outage.CODEC, 1))));

    public static final Codec<Observation> CODEC =
            Codec.decoding(Observation.class, in -> new Observation(
                    SensorInfo.CODEC.decode(in), MEASUREMENT.decode(in)));

    @Override
    public void write(PacketBuffer out) {
        SensorInfo.CODEC.encode(out, this.sensor);
        MEASUREMENT.encode(out, this.measurement);
    }

    @Override
    public void handle(ObservationListener listener) {
        listener.onObservation(this);
    }
}
// @end
