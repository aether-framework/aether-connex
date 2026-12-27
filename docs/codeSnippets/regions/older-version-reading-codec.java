public final class ReadingOfVersion1 implements Codec<Reading> {

    @Override
    public Reading decode(PacketBuffer in) {
        return new Reading(in.readVarInt(), in.readVarIntZigZag(), "main");
    }

    @Override
    public void encode(PacketBuffer out, Reading reading) {
        out.writeVarInt(reading.number());
        out.writeVarIntZigZag(reading.tenthsOfDegree());
    }
}
