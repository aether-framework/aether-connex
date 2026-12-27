@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record StationStatus(
        @Wire(Wire.Encoding.VAR_INT) int readingsSent,
        @Wire(Wire.Encoding.VAR_INT) int readingsWaiting,
        @Wire(Wire.Encoding.BOOLEAN) boolean doorOpen,
        @Wire(Wire.Encoding.ENUM_ORDINAL) Power power,
        @Wire.Text(maxBytes = 200) String remark)
        implements Packet<ReportingListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.readingsSent);
        out.writeVarInt(this.readingsWaiting);
        out.writeBoolean(this.doorOpen);
        out.writeEnum(this.power);
        out.writeString(this.remark);
    }

    @Override
    public void handle(ReportingListener listener) {
        listener.onStatus(this);
    }
}
