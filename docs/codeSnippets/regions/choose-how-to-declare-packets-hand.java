public record SensorReport(int number, int tenthsOfDegree, String sensor)
        implements Packet<SensorListener> {

    public static final Codec<SensorReport> CODEC =
            Codec.decoding(SensorReport.class, in -> new SensorReport(
                    in.readVarInt(), in.readVarIntZigZag(),
                    in.readString(16)));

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
