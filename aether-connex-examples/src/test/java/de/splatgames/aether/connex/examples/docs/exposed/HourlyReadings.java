package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;

import java.util.ArrayList;
import java.util.List;

/** The temperatures of one day of one sensor, one for each full hour that has passed. */
// @start region="untrusted-data-packet"
public record HourlyReadings(String sensor, List<Integer> tenths)
        implements Packet<HourlyReadingsListener> {

    static final int MAX_SENSOR_BYTES = 32;
    static final int MAX_HOURS = 24;
    static final DiagnosticCode IMPOSSIBLE_TEMPERATURE =
            new DiagnosticCode(9001);

    public static final Codec<HourlyReadings> CODEC =
            Codec.decoding(HourlyReadings.class, HourlyReadings::read);

    public HourlyReadings {
        tenths = List.copyOf(tenths);
        if (tenths.size() > MAX_HOURS) {
            throw new IllegalArgumentException("A day has 24 hours");
        }
        if (!tenths.stream().allMatch(HourlyReadings::isPossible)) {
            throw new IllegalArgumentException("No temperature: " + tenths);
        }
    }

    private static boolean isPossible(int tenths) {
        return tenths >= -900 && tenths <= 700;
    }
    // @end

    // @start region="untrusted-data-read"
    private static HourlyReadings read(PacketBuffer in) {
        String sensor = in.readString(MAX_SENSOR_BYTES);
        int count = in.readVarInt();
        if (count > MAX_HOURS) {
            throw new ProtocolViolationException(
                    Diagnostics.ELEMENT_COUNT_EXCEEDS_LIMIT,
                    count + " readings for one day, and 24 are possible.");
        }
        List<Integer> tenths = new ArrayList<>(count);
        for (int hour = 0; hour < count; hour++) {
            int value = in.readVarIntZigZag();
            if (!isPossible(value)) {
                throw new ProtocolViolationException(IMPOSSIBLE_TEMPERATURE,
                        value + " tenths of a degree are no temperature.");
            }
            tenths.add(value);
        }
        return new HourlyReadings(sensor, tenths);
    }
    // @end

    // @start region="untrusted-data-write"
    @Override
    public void write(PacketBuffer out) {
        out.writeString(this.sensor);
        out.writeVarInt(this.tenths.size());
        for (int value : this.tenths) {
            out.writeVarIntZigZag(value);
        }
    }
    // @end

    @Override
    public void handle(HourlyReadingsListener listener) {
        listener.onHourlyReadings(this);
    }
}
