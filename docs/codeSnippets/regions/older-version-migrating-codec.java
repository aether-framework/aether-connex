public record OlderVersionCodec<P>(
        Codec<P> current,
        Function<PacketBuffer, PacketTree> olderShape,
        Function<PacketBuffer, PacketTree> currentShape,
        PacketMigrator<PacketTree> migrator) implements Codec<P> {

    @Override
    public P decode(PacketBuffer in) {
        PacketTree older = this.olderShape.apply(in);
        PacketTree today = this.migrator.migrate(older, FORWARD);
        return rewritten(today::write, this.current::decode);
    }

    @Override
    public void encode(PacketBuffer out, P packet) {
        PacketTree today = rewritten(
                bytes -> this.current.encode(bytes, packet), this.currentShape);
        this.migrator.migrate(today, BACKWARD).write(out);
    }

    private static <R> R rewritten(Consumer<PacketBuffer> writer,
                                   Function<PacketBuffer, R> reader) {
        ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            writer.accept(buffer);
            R result = reader.apply(buffer);
            if (buffer.readableBytes() > 0) {
                throw new IllegalStateException("The shape does not match: "
                        + buffer.readableBytes() + " bytes left");
            }
            return result;
        } finally {
            bytes.release();
        }
    }
}
