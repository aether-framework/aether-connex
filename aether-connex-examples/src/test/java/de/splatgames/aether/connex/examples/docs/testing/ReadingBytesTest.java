package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ReadingBytesTest {

    // @start region="test-a-codec-with-generated-values-bytes"
    @Test
    void theBytesOfAReadingStayTheSame() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            new Reading(1, -125).write(PacketBuffer.wrapping(bytes));
            assertEquals("01f901", ByteBufUtil.hexDump(bytes));
        } finally {
            bytes.release();
        }
    }
    // @end
}
