package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** A measurement with a number that the station never uses for a second one. */
// @start region="reconnect-after-a-lost-connection-reading"
public record NumberedReading(long number, int tenthsOfDegree)
        implements Packet<NumberedReadingListener> {

    public static final Codec<NumberedReading> CODEC =
            Codec.decoding(NumberedReading.class,
                    in -> new NumberedReading(
                            in.readVarLong(), in.readVarIntZigZag()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarLong(this.number);
        out.writeVarIntZigZag(this.tenthsOfDegree);
    }

    @Override
    public void handle(NumberedReadingListener listener) {
        listener.onNumberedReading(this);
    }
}
// @end
