public record SensorInfo(int number, String name, Position position) {

    public static final Codec<SensorInfo> CODEC = CodecCombinators.record3(
            CodecCombinators.declaring(Codecs.VAR_INT, 1), SensorInfo::number,
            CodecCombinators.declaring(Codecs.string(16), 1), SensorInfo::name,
            Position.CODEC, SensorInfo::position,
            SensorInfo::new);
}
