package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.Codecs;
import de.splatgames.aether.connex.examples.docs.station.Reading;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** A list, a map, and an optional value in one packet. */
// @start region="send-lists-maps-and-optional-values-packet"
public record DailySummary(List<Reading> readings,
                           Map<Sensor, Integer> batteryPercent,
                           Optional<String> remark)
        implements Packet<SummaryListener> {

    private static final Codec<List<Reading>> READINGS =
            CodecCombinators.list(one(Reading.CODEC), 24);
    private static final Codec<Map<Sensor, Integer>> BATTERIES =
            CodecCombinators.map(one(Codecs.enumConstant(Sensor.class)),
                    one(Codecs.VAR_INT), 3);
    private static final Codec<Optional<String>> REMARK =
            CodecCombinators.optional(one(Codecs.string(128)));

    public static final Codec<DailySummary> CODEC =
            Codec.decoding(DailySummary.class, in -> new DailySummary(
                    READINGS.decode(in), BATTERIES.decode(in),
                    REMARK.decode(in)));

    @Override
    public void write(PacketBuffer out) {
        READINGS.encode(out, this.readings);
        BATTERIES.encode(out, this.batteryPercent);
        REMARK.encode(out, this.remark);
    }

    private static <T> Codec<T> one(Codec<T> codec) {
        return CodecCombinators.declaring(codec, 1);
    }
    // @end

    // @start region="send-lists-maps-and-optional-values-copy"
    public DailySummary {
        readings = List.copyOf(readings);
        batteryPercent = Collections.unmodifiableMap(
                new LinkedHashMap<>(batteryPercent));
        Objects.requireNonNull(remark);
    }
    // @end

    @Override
    public void handle(SummaryListener listener) {
        listener.onSummary(this);
    }
}
