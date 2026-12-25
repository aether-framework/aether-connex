package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.examples.docs.station.Login;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

class LoginLimitTest {

    // @start region="test-that-a-packet-is-refused-code"
    @Test
    void aNameOf65BytesIsRefusedWithItsCode() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            new Login("x".repeat(65), "secret").write(buffer);

            ProtocolViolationException refusal = assertThrows(
                    ProtocolViolationException.class,
                    () -> Login.CODEC.decode(buffer));
            assertEquals("AC2003", refusal.code().id());
        } finally {
            bytes.release();
        }
    }
    // @end

    @Test
    void aNameOf64BytesIsRead() {
        ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer buffer = PacketBuffer.wrapping(bytes);
            Login login = new Login("x".repeat(64), "secret");
            login.write(buffer);
            assertEquals(login, Login.CODEC.decode(buffer));
        } finally {
            bytes.release();
        }
    }
}
