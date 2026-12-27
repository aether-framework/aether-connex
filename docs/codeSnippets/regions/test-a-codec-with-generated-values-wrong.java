public record Wind(int degrees, int speed) implements Packet<WindListener> {

    public static final Codec<Wind> CODEC = Codec.decoding(Wind.class,
            in -> new Wind(in.readVarInt(), in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.speed);
        out.writeVarInt(this.degrees);
    }

    @Override
    public void handle(WindListener listener) {
        listener.onWind(this);
    }
}
