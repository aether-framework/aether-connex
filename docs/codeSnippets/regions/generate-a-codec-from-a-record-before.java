public record WindReading(int number, int speed, String sensor)
        implements Packet<WindListener> {

    static final int MAX_SENSOR_BYTES = 16;
    public static final Codec<WindReading> CODEC =
            Codec.decoding(WindReading.class, WindReading::read);

    private static WindReading read(PacketBuffer in) {
        return new WindReading(in.readVarInt(), in.readVarInt(),
                in.readString(MAX_SENSOR_BYTES));
    }
