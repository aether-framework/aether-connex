public record TimedReading(Instant measuredAt, int tenthsOfDegree)
        implements Packet<TimedReadingListener> {

    public static final Codec<TimedReading> CODEC =
            Codec.decoding(TimedReading.class, in -> new TimedReading(
                    Instant.ofEpochMilli(in.readVarLong()),
                    in.readVarIntZigZag()));

    public TimedReading {
        measuredAt = measuredAt.truncatedTo(ChronoUnit.MILLIS);
    }

    @Override
    public void write(PacketBuffer out) {
        out.writeVarLong(this.measuredAt.toEpochMilli());
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(TimedReadingListener listener) {
        listener.onTimedReading(this);
    }
}
