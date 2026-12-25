package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.Codecs;

/** A sensor with its place: an object inside an object. */
// @start region="send-nested-and-alternative-values-sensor"
public record SensorInfo(int number, String name, Position position) {

    public static final Codec<SensorInfo> CODEC = CodecCombinators.record3(
            CodecCombinators.declaring(Codecs.VAR_INT, 1), SensorInfo::number,
            CodecCombinators.declaring(Codecs.string(16), 1), SensorInfo::name,
            Position.CODEC, SensorInfo::position,
            SensorInfo::new);
}
// @end
