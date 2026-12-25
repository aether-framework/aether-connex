@Override
public void write(PacketBuffer out) {
    out.writeString(this.sensor);
    out.writeVarInt(this.tenths.size());
    for (int value : this.tenths) {
        out.writeVarIntZigZag(value);
    }
}
