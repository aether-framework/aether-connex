public final class ReadingShapes {

    public static final Codec<Reading> VERSION_1 = new OlderVersionCodec<>(
            Reading.CODEC, ReadingShapes::version1, ReadingShapes::version2,
            new ReadingMigrator());

    private ReadingShapes() {
    }

    static PacketTree version1(PacketBuffer in) {
        return new PacketTree.Fields(List.of(
                new NamedField("number", PacketTree.readVarInt(in)),
                new NamedField("tenths", PacketTree.readVarIntZigZag(in))));
    }

    static PacketTree version2(PacketBuffer in) {
        return new PacketTree.Fields(List.of(
                new NamedField("number", PacketTree.readVarInt(in)),
                new NamedField("tenths", PacketTree.readVarIntZigZag(in)),
                new NamedField("sensor",
                        PacketTree.readString(in, Reading.MAX_SENSOR_BYTES))));
    }
}
