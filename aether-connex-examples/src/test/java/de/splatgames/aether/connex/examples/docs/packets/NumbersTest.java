package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.codec.Codecs;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class NumbersTest {

    @Test
    void theBytesOfIntsAreTheseInEachEncoding() throws Exception {
        final StringBuilder table = new StringBuilder("value     INT          VAR_INT   VAR_INT_ZIG_ZAG\n");
        for (final int value : new int[]{0, 1, -1, 63, 64, 127, 128, -125, 300, 16_383, 16_384,
                1_048_575, 1_048_576, 2_097_151, 2_097_152}) {
            table.append(String.format("%-9d %-12s %-9s %s\n", value, hex(Codecs.INT, value),
                    hex(Codecs.VAR_INT, value), hex(Codecs.VAR_INT_ZIG_ZAG, value)));
        }
        assertThat(table.toString()).isEqualTo(Samples.text("numbers.txt"));
    }

    @Test
    void theLengthOfLongsIsThisInEachEncoding() throws Exception {
        final StringBuilder table = new StringBuilder(
                "value                 LONG  VAR_LONG  VAR_LONG_ZIG_ZAG\n");
        for (final long value : new long[]{1, -1, 300, 1_798_070_400_000L, Long.MAX_VALUE, Long.MIN_VALUE}) {
            table.append(String.format("%-21d %-5d %-9d %d\n", value, length(Codecs.LONG, value),
                    length(Codecs.VAR_LONG, value), length(Codecs.VAR_LONG_ZIG_ZAG, value)));
        }
        assertThat(table.toString()).isEqualTo(Samples.text("long-numbers.txt"));
    }

    @Test
    void aStatusSurvivesTheWayIncludingTheUnsignedByte() {
        CodecProperties.checkAll(StationStatus.CODEC, random -> new StationStatus(random.nextInt(2_000_000),
                random.nextInt(-600, 600), random.nextInt(256), random.nextLong()));
        assertThatThrownBy(() -> new StationStatus(1, 1, 256, 1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void aTimeComesBackToTheMillisecond() {
        CodecProperties.checkAll(TimedReading.CODEC, random -> new TimedReading(
                Instant.ofEpochSecond(random.nextLong(4_000_000_000L), random.nextInt(1_000_000_000)),
                random.nextInt(-600, 600)));
        assertThat(length(Codecs.VAR_LONG, Instant.parse("1969-12-31T00:00:00Z").toEpochMilli())).isEqualTo(10);
    }

    @Test
    void aNegativeNumberIsRefusedByTheSender() throws Exception {
        assertThatThrownBy(() -> hexOrThrow(Codecs.VAR_INT, -125)).isInstanceOf(IllegalArgumentException.class)
                .hasMessage(Samples.text("negative.txt").strip());
    }

    private static <T> String hex(final Codec<T> codec, final T value) {
        try {
            return hexOrThrow(codec, value);
        } catch (final IllegalArgumentException refused) {
            return "refused";
        }
    }

    private static <T> int length(final Codec<T> codec, final T value) {
        return (hexOrThrow(codec, value).length() + 1) / 3;
    }

    private static <T> String hexOrThrow(final Codec<T> codec, final T value) {
        final ByteBuf bytes = Unpooled.buffer();
        codec.encode(PacketBuffer.wrapping(bytes), value);
        return Samples.spaced(ByteBufUtil.hexDump(bytes));
    }
}
