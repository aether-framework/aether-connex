package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

import java.nio.charset.StandardCharsets;

/** One wind measurement: its number, the speed in tenths of a meter per second, and the sensor. */
// @start region="write-a-packet-and-its-codec-packet"
public record WindReading(int number, int speed, String sensor)
        implements Packet<WindListener> {

    public static final int MAX_SENSOR_BYTES = 16;
    public static final Codec<WindReading> CODEC =
            Codec.decoding(WindReading.class, WindReading::read);

    public WindReading {
        if (sensor.getBytes(StandardCharsets.UTF_8).length > MAX_SENSOR_BYTES) {
            throw new IllegalArgumentException("sensor name too long");
        }
    }

    private static WindReading read(PacketBuffer in) {
        return new WindReading(in.readVarInt(), in.readVarInt(),
                in.readString(MAX_SENSOR_BYTES));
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
// @end
