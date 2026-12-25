private static Reading read(PacketBuffer in) {
    PacketTree older = new PacketTree.Fields(List.of(
            new NamedField("number", PacketTree.readVarInt(in)),
            new NamedField("tenths", PacketTree.readVarIntZigZag(in))));
    PacketTree today = MIGRATOR.migrate(older, MigrationDirection.FORWARD);
    ByteBuf bytes = Unpooled.buffer();
    try {
        PacketBuffer buffer = PacketBuffer.wrapping(bytes);
        today.write(buffer);
        Reading reading = Reading.CODEC.decode(buffer);
        if (buffer.readableBytes() > 0) {
            throw new IllegalStateException(
                    "The fixes do not end in the fields of today");
        }
        return reading;
    } finally {
        bytes.release();
    }
}
