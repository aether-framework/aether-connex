public record Hello(int version) implements Packet<HelloListener> {

    public static final Codec<Hello> CODEC = Codec.decoding(Hello.class,
            in -> new Hello(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.version);
    }

    @Override
    public void handle(HelloListener listener) {
        listener.onHello(this);
    }
}
