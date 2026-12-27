public record ReadingBatch(List<Reading> readings)
        implements Packet<BatchListener> {

    public static final int MAX_READINGS = 150;

    private static final Codec<List<Reading>> READINGS = CodecCombinators.list(
            CodecCombinators.declaring(Reading.CODEC, 1), MAX_READINGS);

    public static final Codec<ReadingBatch> CODEC =
            Codec.decoding(ReadingBatch.class,
                    in -> new ReadingBatch(READINGS.decode(in)));

    public ReadingBatch {
        readings = List.copyOf(readings);
    }

    @Override
    public void write(PacketBuffer out) {
        READINGS.encode(out, this.readings);
    }

    @Override
    public void handle(BatchListener listener) {
        listener.onBatch(this);
    }
}
