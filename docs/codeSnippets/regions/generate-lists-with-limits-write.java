@Override
public void write(PacketBuffer out) {
    out.writeVarInt(this.tenthsOfDegree.size());
    for (int value : this.tenthsOfDegree) {
        out.writeVarIntZigZag(value);
    }
    out.writeVarInt(this.warnings.size());
    for (String warning : this.warnings) {
        out.writeString(warning);
    }
}
