public record StillHere() implements Packet<StillHereListener> {

    public static final Codec<StillHere> CODEC =
            Codec.decoding(StillHere.class, in -> new StillHere());

    @Override
    public void write(PacketBuffer out) {
        // The packet id says everything.
    }

    @Override
    public void handle(StillHereListener listener) {
        listener.onStillHere(this);
    }
}
