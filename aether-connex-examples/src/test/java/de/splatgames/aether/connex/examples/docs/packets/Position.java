package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.codec.CodecCombinators;
import de.splatgames.aether.connex.codec.Codecs;

/** A place, in millionths of a degree. */
// @start region="send-nested-and-alternative-values-position"
public record Position(int latitude, int longitude) {

    public static final Codec<Position> CODEC = CodecCombinators.record2(
            CodecCombinators.declaring(Codecs.INT, 1), Position::latitude,
            CodecCombinators.declaring(Codecs.INT, 1), Position::longitude,
            Position::new);
}
// @end
