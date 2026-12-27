public record StationStatus(int uptimeHours, int tenthsOfDegree,
                            int signalStrength, long serial)
        implements Packet<StatusListener> {

    public static final Codec<StationStatus> CODEC =
            Codec.decoding(StationStatus.class, in -> new StationStatus(
                    in.readVarInt(),          // counts up from 0
                    in.readVarIntZigZag(),    // below zero in winter
                    in.readByte() & 0xFF,     // 0 to 255
                    in.readLong()));          // random, uses all 64 bits

    public StationStatus {
        if (signalStrength < 0 || signalStrength > 255) {
            throw new IllegalArgumentException("signalStrength: 0 to 255");
        }
    }

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.uptimeHours);
        out.writeVarIntZigZag(this.tenthsOfDegree);
        out.writeByte((byte) this.signalStrength);
        out.writeLong(this.serial);
    }

    @Override
    public void handle(StatusListener listener) {
        listener.onStatus(this);
    }
}
