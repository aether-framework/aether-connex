public final class ReadingStoredOfVersion1 implements Codec<ReadingStored> {

    @Override
    public ReadingStored decode(PacketBuffer in) {
        return new ReadingStored(in.readVarInt(), 60);
    }

    @Override
    public void encode(PacketBuffer out, ReadingStored answer) {
        out.writeVarInt(answer.number());
    }
}
