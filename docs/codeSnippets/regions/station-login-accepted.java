public record LoginAccepted(int secondsBetweenReadings)
        implements Packet<LoginAnswerListener> {

    public static final Codec<LoginAccepted> CODEC =
            Codec.decoding(LoginAccepted.class,
                    in -> new LoginAccepted(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.secondsBetweenReadings);
    }

    @Override
    public void handle(LoginAnswerListener listener) {
        listener.onLoginAccepted(this);
    }
}
