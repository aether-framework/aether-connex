public record Login(String station, String token)
        implements Packet<LoginListener> {

    public static final Codec<Login> CODEC = Codec.decoding(Login.class,
            in -> new Login(in.readString(64), in.readString(128)));

    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.station);
        out.writeString(this.token);
    }

    @Override
    public void handle(LoginListener listener) {
        listener.onLogin(this);
    }
}
