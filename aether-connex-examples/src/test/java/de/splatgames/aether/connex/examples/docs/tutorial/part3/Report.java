package de.splatgames.aether.connex.examples.docs.tutorial.part3;

// @start region="tutorial-3-report"
import de.splatgames.aether.connex.api.annotation.Element;
import de.splatgames.aether.connex.api.annotation.PacketType;
import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.protocol.PacketDirection;

import java.util.List;

@PacketType(phase = "reporting", direction = PacketDirection.TO_ACCEPTOR)
public record Report(
        @Wire(Wire.Encoding.VAR_INT)
        int firstNumber,
        @Element(maxElements = Report.MAX_READINGS,
                of = Wire.Encoding.VAR_INT_ZIG_ZAG)
        List<Integer> tenthsOfDegree) implements Packet<ReadingListener> {

    public static final int MAX_READINGS = 100;

    @Override
    public void write(PacketBuffer out) {
        out.writeVarInt(firstNumber);
        out.writeVarInt(tenthsOfDegree.size());
        for (int tenths : tenthsOfDegree) {
            out.writeVarIntZigZag(tenths);
        }
    }

    @Override
    public void handle(ReadingListener listener) {
        listener.onReport(this);
    }
}
// @end
