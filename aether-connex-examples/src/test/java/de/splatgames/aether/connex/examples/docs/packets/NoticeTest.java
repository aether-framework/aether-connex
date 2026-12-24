package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class NoticeTest {

    @Test
    void aNoticeIsTheseBytesAndComesBack() throws Exception {
        final ByteBuf bytes = Unpooled.buffer();
        Notice.CODEC.encode(PacketBuffer.wrapping(bytes),
                new Notice(Severity.STORM, "B\u00f6en", new byte[]{0x5a, 0x17}));
        assertThat(Samples.spaced(ByteBufUtil.hexDump(bytes))).isEqualTo(Samples.bytesIn("notice-body.txt"));
        final Notice back = Notice.CODEC.decode(PacketBuffer.wrapping(bytes));
        assertThat(back.severity()).isEqualTo(Severity.STORM);
        assertThat(back.text()).isEqualTo("B\u00f6en");
        assertThat(back.signature()).containsExactly(0x5a, 0x17);
    }

    @Test
    void charactersAndBytesDiffer() throws Exception {
        final StringBuilder table = new StringBuilder("text        characters  bytes\n");
        for (final String text : new String[]{"north-pier", "B\u00f6en", "-12 \u00b0C", "\u6771\u4eac"}) {
            table.append(String.format("%-11s %-11d %d\n", text, text.length(),
                    text.getBytes(StandardCharsets.UTF_8).length));
        }
        assertThat(table.toString()).isEqualTo(Samples.text("text-lengths.txt"));
    }

    @Test
    void theReaderRefusesWhatIsTooLongOrUnknown() throws Exception {
        final String output = refusal(out -> {
            out.writeEnum(Severity.INFO);
            out.writeString("x".repeat(201));
            out.writeByteArray(new byte[0]);
        }) + refusal(out -> {
            out.writeVarInt(3);
            out.writeString("hail");
            out.writeByteArray(new byte[0]);
        });
        assertThat(output).isEqualTo(Samples.text("notice-refused.txt"));
    }

    // @start region="send-text-bytes-and-enums-test"
    @Test
    void theLimitCountsBytes() {
        byte[] unsigned = {};
        String longest = "\u00f6".repeat(100);    // 100 characters, 200 bytes
        PacketBuffer bytes = PacketBuffer.wrapping(Unpooled.buffer());
        Notice.CODEC.encode(bytes,
                new Notice(Severity.INFO, longest, unsigned));
        assertThat(Notice.CODEC.decode(bytes).text()).isEqualTo(longest);
        assertThatThrownBy(() ->
                new Notice(Severity.INFO, longest + "!", unsigned))
                .isInstanceOf(IllegalArgumentException.class);
    }
    // @end

    @Test
    void halfAnEmojiIsRefusedByTheSender() {
        final String cut = "sun \ud83c\udf1e".substring(0, 5);
        assertThatThrownBy(() -> new Notice(Severity.INFO, cut, new byte[0])
                .write(PacketBuffer.wrapping(Unpooled.buffer())))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static String refusal(final Consumer<PacketBuffer> write) {
        final PacketBuffer buffer = PacketBuffer.wrapping(Unpooled.buffer());
        write.accept(buffer);
        return catchThrowableOfType(ProtocolViolationException.class, () -> Notice.CODEC.decode(buffer))
                .getMessage() + "\n";
    }
}
