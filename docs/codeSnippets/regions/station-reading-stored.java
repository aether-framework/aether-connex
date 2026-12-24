public record ReadingStored(int number)
        implements Packet<ReadingAnswerListener> {

    public static final Codec<ReadingStored> CODEC =
            Codec.decoding(ReadingStored.class,
                    in -> new ReadingStored(in.readVarInt()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
    }

    @Override
    public void handle(ReadingAnswerListener listener) {
        listener.onReadingStored(this);
    }
}
