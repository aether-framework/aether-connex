public record SensorGroup(String name, List<SensorGroup> groups)
        implements Writable {

    public static final Codec<SensorGroup> CODEC =
            Codec.decoding(SensorGroup.class, SensorGroup::read);

    private static final Codec<List<SensorGroup>> GROUPS =
            CodecCombinators.list(CodecCombinators.declaring(CODEC, 1), 8);

    private static SensorGroup read(PacketBuffer in) {
        return new SensorGroup(in.readString(16), GROUPS.decode(in));
    }

    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.name);
        GROUPS.encode(out, this.groups);
    }
}
