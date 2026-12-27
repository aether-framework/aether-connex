@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record Reading(
        @Wire(Wire.Encoding.VAR_INT) int number,
        @Wire(Wire.Encoding.VAR_INT_ZIG_ZAG) int tenthsOfDegree)
        implements Packet<ReportingListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(ReportingListener listener) {
        listener.onReading(this);
    }
}
