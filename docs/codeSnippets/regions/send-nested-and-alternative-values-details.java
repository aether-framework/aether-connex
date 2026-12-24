public record SensorDetails(int number, String name, int heightInCentimeters,
                            boolean heated, Position position)
        implements Writable {

    public static final Codec<SensorDetails> CODEC =
            Codec.decoding(SensorDetails.class, in -> new SensorDetails(
                    in.readVarInt(), in.readString(16), in.readVarInt(),
                    in.readBoolean(), Position.CODEC.decode(in)));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeString(this.name);
        out.writeVarInt(this.heightInCentimeters);
        out.writeBoolean(this.heated);
        Position.CODEC.encode(out, this.position);
    }
}
