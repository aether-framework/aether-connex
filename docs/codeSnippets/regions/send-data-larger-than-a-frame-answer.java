public record PartStored(int index) implements Packet<PhotoAnswerListener> {

    public static final Codec<PartStored> CODEC =
            Codec.decoding(PartStored.class,
                    in -> new PartStored(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.index);
    }

    @Override
    public void handle(PhotoAnswerListener listener) {
        listener.onPartStored(this);
    }
}
