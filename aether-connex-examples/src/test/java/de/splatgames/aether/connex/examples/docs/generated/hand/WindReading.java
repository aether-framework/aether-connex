package de.splatgames.aether.connex.examples.docs.generated.hand;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import java.nio.charset.StandardCharsets;

/** One wind measurement, before its codec is generated. */
// @start region="generate-a-codec-from-a-record-before"
public record WindReading(int number, int speed, String sensor)
        implements Packet<WindListener> {

    static final int MAX_SENSOR_BYTES = 16;
    public static final Codec<WindReading> CODEC =
            Codec.decoding(WindReading.class, WindReading::read);

    private static WindReading read(PacketBuffer in) {
        return new WindReading(in.readVarInt(), in.readVarInt(),
                in.readString(MAX_SENSOR_BYTES));
    }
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
