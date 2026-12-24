public record Reading(
        int number,
        int tenthsOfDegree)
        implements Packet<StationListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(StationListener listener) {
        listener.onReading(this);
    }
}
