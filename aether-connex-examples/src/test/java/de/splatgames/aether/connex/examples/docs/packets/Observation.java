package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.CodecCombinators.UnionCase;
import de.splatgames.aether.connex.examples.docs.packets.Measurement.Kind;

import java.util.Map;

/** A sensor and what it measured, whatever kind that is. */
// @start region="send-nested-and-alternative-values-packet"
public record Observation(SensorInfo sensor, Measurement measurement)
        implements Packet<ObservationListener> {

    private static final UnionCase<Temperature> TEMPERATURE =
            new UnionCase<>(Temperature.class, one(Temperature.CODEC));
    private static final UnionCase<Wind> WIND =
            new UnionCase<>(Wind.class, Wind.CODEC);
    private static final UnionCase<Outage> OUTAGE =
            new UnionCase<>(Outage.class, one(Outage.CODEC));

    private static final Codec<Measurement> MEASUREMENT =
            CodecCombinators.union(Kind.class, Measurement::kind, Map.of(
                    Kind.TEMPERATURE, TEMPERATURE,
                    Kind.WIND, WIND,
                    Kind.OUTAGE, OUTAGE));

    public static final Codec<Observation> CODEC =
            Codec.decoding(Observation.class, in -> new Observation(
                    SensorInfo.CODEC.decode(in), MEASUREMENT.decode(in)));

    @Override
    public void write(PacketBuffer out) {
        SensorInfo.CODEC.encode(out, this.sensor);
        MEASUREMENT.encode(out, this.measurement);
    }

    private static <T> Codec<T> one(Codec<T> codec) {
        return CodecCombinators.declaring(codec, 1);
    }
    // @end

    @Override
    public void handle(ObservationListener listener) {
        listener.onObservation(this);
    }
}
