public record NumberedAnswer(long number, boolean stored)
        implements Packet<NumberedAnswerListener> {

    public static final Codec<NumberedAnswer> CODEC =
            Codec.decoding(NumberedAnswer.class,
                    in -> new NumberedAnswer(
                            in.readVarLong(), in.readBoolean()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarLong(this.number);
        out.writeBoolean(this.stored);
    }

    @Override
    public void handle(NumberedAnswerListener listener) {
        listener.onNumberedAnswer(this);
    }
}
