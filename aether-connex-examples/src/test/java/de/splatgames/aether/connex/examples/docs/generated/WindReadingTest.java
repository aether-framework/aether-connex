package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class WindReadingTest {

    @Test
    void writeAndTheGeneratedCodecAgree() {
        CodecProperties.checkAll(WindReadingCodec.codec(), random -> new WindReading(
                random.nextInt(100_000), random.nextInt(1000), "mast-" + random.nextInt(100)));
    }

    @Test
    void theBytesAreTheOnesOfTheCodecByHand() {
        final var before = new de.splatgames.aether.connex.examples.docs.generated.hand.WindReading(7, 125, "mast");
        final var after = new WindReading(7, 125, "mast");
        final Codec<de.splatgames.aether.connex.examples.docs.generated.hand.WindReading> byHand =
                de.splatgames.aether.connex.examples.docs.generated.hand.WindReading.CODEC;
        assertThat(bytes(byHand, before)).isEqualTo(bytes(WindReadingCodec.codec(), after));
        assertThat(copy(byHand, before, WindReadingCodec.codec())).isEqualTo(after);
        assertThat(copy(WindReadingCodec.codec(), after, byHand)).isEqualTo(before);
    }

    private static <T> String bytes(final Codec<T> codec, final T packet) {
        final ByteBuf buffer = Unpooled.buffer();
        try {
            codec.encode(PacketBuffer.wrapping(buffer), packet);
            return ByteBufUtil.hexDump(buffer);
        } finally {
            buffer.release();
        }
    }

    private static <A, B> B copy(final Codec<A> writer, final A packet, final Codec<B> reader) {
        final ByteBuf buffer = Unpooled.buffer();
        try {
            final PacketBuffer both = PacketBuffer.wrapping(buffer);
            writer.encode(both, packet);
            final B result = reader.decode(both);
            assertThat(buffer.isReadable()).isFalse();
            return result;
        } finally {
            buffer.release();
        }
    }
}
