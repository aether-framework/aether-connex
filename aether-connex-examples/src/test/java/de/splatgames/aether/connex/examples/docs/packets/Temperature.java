package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import de.splatgames.aether.connex.api.codec.Codec;

/** A temperature in tenths of a degree Celsius. */
// @start region="send-nested-and-alternative-values-temperature"
public record Temperature(int tenthsOfDegree)
        implements Measurement, Writable {

    public static final Codec<Temperature> CODEC =
            Codec.decoding(Temperature.class,
                    in -> new Temperature(in.readVarIntZigZag()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public Kind kind() {
        return Kind.TEMPERATURE;
    }
}
// @end
