public record Temperature(int tenthsOfDegree)
        implements Measurement, Writable {

    public static final Codec<Temperature> CODEC =
            Codec.decoding(Temperature.class,
                    in -> new Temperature(in.readVarIntZigZag()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public Kind kind() {
        return Kind.TEMPERATURE;
    }
}
