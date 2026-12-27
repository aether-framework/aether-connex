public record SensorReport(int number, int tenthsOfDegree, String sensor)
        implements Packet<SensorListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
        out.writeString(this.sensor);
    }

    @Override
    public void handle(SensorListener listener) {
        listener.onReport(this);
    }
}
