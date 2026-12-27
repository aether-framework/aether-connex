@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record WindReading(
        @Wire(Wire.Encoding.VAR_INT) int number,
        @Wire(Wire.Encoding.VAR_INT) int speed,
        @Wire.Text(maxBytes = WindReading.MAX_SENSOR_BYTES) String sensor)
        implements Packet<WindListener> {

    static final int MAX_SENSOR_BYTES = 16;
