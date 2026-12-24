public record NewInterval(int secondsBetweenReadings)
        implements Packet<NewIntervalListener> {

    public static final Codec<NewInterval> CODEC =
            Codec.decoding(NewInterval.class,
                    in -> new NewInterval(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.secondsBetweenReadings);
    }

    @Override
    public void handle(NewIntervalListener listener) {
        listener.onNewInterval(this);
    }
}
