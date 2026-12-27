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
