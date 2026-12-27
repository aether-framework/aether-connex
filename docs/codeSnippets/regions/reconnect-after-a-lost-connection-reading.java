public record NumberedReading(long number, int tenthsOfDegree)
        implements Packet<NumberedReadingListener> {

    public static final Codec<NumberedReading> CODEC =
            Codec.decoding(NumberedReading.class,
                    in -> new NumberedReading(
                            in.readVarLong(), in.readVarIntZigZag()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarLong(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(NumberedReadingListener listener) {
        listener.onNumberedReading(this);
    }
}
