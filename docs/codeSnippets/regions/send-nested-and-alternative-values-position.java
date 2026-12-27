public record Position(int latitude, int longitude) {

    public static final Codec<Position> CODEC = CodecCombinators.record2(
            CodecCombinators.declaring(Codecs.INT, 1), Position::latitude,
            CodecCombinators.declaring(Codecs.INT, 1), Position::longitude,
            Position::new);
}
