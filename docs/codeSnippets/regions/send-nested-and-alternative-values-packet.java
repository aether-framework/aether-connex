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
