package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.Codecs;

/** Speed in tenths of a meter per second, and the direction in degrees. */
public record Wind(int speed, int degrees) implements Measurement {

    public static final Codec<Wind> CODEC = CodecCombinators.record2(
            CodecCombinators.declaring(Codecs.VAR_INT, 1), Wind::speed,
            CodecCombinators.declaring(Codecs.VAR_INT, 1), Wind::degrees,
            Wind::new);

    @Override
    public Kind kind() {
        return Kind.WIND;
    }
}
