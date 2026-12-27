package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import java.nio.charset.StandardCharsets;

/** One wind measurement, with a generated codec for the same bytes as before. */
// @start region="generate-a-codec-from-a-record-after"
@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record WindReading(
        @Wire(Wire.Encoding.VAR_INT) int number,
        @Wire(Wire.Encoding.VAR_INT) int speed,
        @Wire.Text(maxBytes = WindReading.MAX_SENSOR_BYTES) String sensor)
        implements Packet<WindListener> {

    static final int MAX_SENSOR_BYTES = 16;
// @end

    public WindReading {
        if (sensor.getBytes(StandardCharsets.UTF_8).length > MAX_SENSOR_BYTES) {
            throw new IllegalArgumentException("sensor name too long");
        }
    }

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(this.number);
        out.writeVarInt(this.speed);
        out.writeString(this.sensor);
    }

    @Override
    public void handle(WindListener listener) {
        listener.onWind(this);
    }
}
