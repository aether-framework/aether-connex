package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;

/** Says that the collector has a reading, or that it cannot store it. */
// @start region="reconnect-after-a-lost-connection-answer"
public record NumberedAnswer(long number, boolean stored)
        implements Packet<NumberedAnswerListener> {

    public static final Codec<NumberedAnswer> CODEC =
            Codec.decoding(NumberedAnswer.class,
                    in -> new NumberedAnswer(
                            in.readVarLong(), in.readBoolean()));

    @Override
    public void write(PacketBuffer out) {
        out.writeVarLong(this.number);
        out.writeBoolean(this.stored);
    }

    @Override
    public void handle(NumberedAnswerListener listener) {
        listener.onNumberedAnswer(this);
    }
}
// @end
