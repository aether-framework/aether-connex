public record StationStatus(
        int readingsSent,
        boolean doorOpen,
        Power power,
        String remark)
        implements Packet<StationListener> {

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.readingsSent);
        out.writeBoolean(this.doorOpen);
        out.writeEnum(this.power);
        out.writeString(this.remark);
    }

    @Override
    public void handle(StationListener listener) {
        listener.onStatus(this);
    }
}
