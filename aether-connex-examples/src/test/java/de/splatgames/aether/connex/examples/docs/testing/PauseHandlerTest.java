package de.splatgames.aether.connex.examples.docs.testing;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.embedded.EmbeddedChannel;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

class PauseHandlerTest {

    // @start region="find-a-buffer-leak-test"
    @Test
    void aDiscardedBufferIsReleased() {
        PauseHandler handler = new PauseHandler();
        EmbeddedChannel channel = new EmbeddedChannel(handler);
        try {
            handler.pause(true);
            ByteBuf bytes = Unpooled.buffer().writeInt(42);

            channel.writeInbound(bytes);

            assertEquals(0, bytes.refCnt());
        } finally {
            channel.finishAndReleaseAll();
        }
    }
    // @end

    @Test
    void aBufferIsPassedOnWhenTheCollectorIsNotPaused() {
        EmbeddedChannel channel = new EmbeddedChannel(new PauseHandler());
        try {
            ByteBuf bytes = Unpooled.buffer().writeInt(42);
            channel.writeInbound(bytes);
            assertSame(bytes, channel.readInbound());
            assertEquals(1, bytes.refCnt());
            bytes.release();
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
