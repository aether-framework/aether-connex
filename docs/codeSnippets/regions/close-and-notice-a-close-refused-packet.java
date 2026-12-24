public record LoginRefused(String reason)
        implements Packet<LoginRefusedListener> {

    public static final Codec<LoginRefused> CODEC =
            Codec.decoding(LoginRefused.class,
                    in -> new LoginRefused(in.readString(200)));

    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.reason);
    }

    @Override
    public void handle(LoginRefusedListener listener) {
        listener.onLoginRefused(this);
    }
}
