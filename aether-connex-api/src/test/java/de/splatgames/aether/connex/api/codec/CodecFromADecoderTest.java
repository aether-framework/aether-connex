package de.splatgames.aether.connex.api.codec;

import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.buffer.Writable;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.api.packet.PacketListener;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CodecFromADecoderTest {

    private static final int LARGEST_TEXT = 64;

    private static final Codec<Greeting> GREETING =
            Codec.decoding(Greeting.class, buffer -> new Greeting(buffer.readString(LARGEST_TEXT)));

    @Test
    void refusesANullTypeAtTheFactoryRatherThanAtTheFirstDecode() {
        assertThatThrownBy(() -> Codec.decoding(null, buffer -> new Greeting(buffer.readString(LARGEST_TEXT))))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("type");
    }

    @Test
    void refusesANullDecoderAtTheFactoryRatherThanAtTheFirstDecode() {
        assertThatThrownBy(() -> Codec.decoding(Greeting.class, null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("decoder");
    }

    @Test
    void writesTheValueByCallingTheValuesOwnWriteAndNothingElse() {
        final ByteBuf frame = Unpooled.buffer();
        final ByteBuf byTheValueItself = Unpooled.buffer();
        try {
            final Greeting greeting = new Greeting("ada");

            GREETING.encode(PacketBuffer.wrapping(frame), greeting);
            greeting.write(PacketBuffer.wrapping(byTheValueItself));

            assertThat(ByteBufUtil.getBytes(frame)).isEqualTo(ByteBufUtil.getBytes(byTheValueItself));
        } finally {
            frame.release();
            byTheValueItself.release();
        }
    }

    @Test
    void callsTheValuesOwnWriteOnceForOneEncode() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            final AtomicInteger writes = new AtomicInteger();

            Codec.decoding(CountingWritable.class, buffer -> new CountingWritable(writes))
                    .encode(PacketBuffer.wrapping(frame), new CountingWritable(writes));

            assertThat(writes).hasValue(1);
        } finally {
            frame.release();
        }
    }

    @Test
    void readsTheValueByCallingTheDecoderItWasGiven() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(frame).writeString("ada");

            assertThat(GREETING.decode(PacketBuffer.wrapping(frame))).isEqualTo(new Greeting("ada"));
        } finally {
            frame.release();
        }
    }

    @Test
    void consumesExactlyTheBytesTheDecoderReadAndLeavesTheRestOfTheFrameAlone() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            final PacketBuffer written = PacketBuffer.wrapping(frame);
            written.writeString("ada");
            written.writeVarInt(7);

            final PacketBuffer read = PacketBuffer.wrapping(frame);
            assertThat(GREETING.decode(read)).isEqualTo(new Greeting("ada"));
            assertThat(read.readVarInt()).isEqualTo(7);
        } finally {
            frame.release();
        }
    }

    @Test
    void letsWhateverTheDecoderThrowsReachTheCallerUntranslated() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            final Codec<Greeting> refusing = Codec.decoding(Greeting.class, buffer -> {
                throw new IllegalStateException("the decoder said no");
            });

            assertThatThrownBy(() -> refusing.decode(PacketBuffer.wrapping(frame)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("the decoder said no");
        } finally {
            frame.release();
        }
    }

    @Test
    void aDecoderThatReturnsNullMakesDecodeReturnNullRatherThanBeingGuardedAgainstIt() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            final Codec<Greeting> returningNull = Codec.decoding(Greeting.class, buffer -> null);

            assertThat(returningNull.decode(PacketBuffer.wrapping(frame))).isNull();
        } finally {
            frame.release();
        }
    }

    @Test
    void isAnOrdinaryCodecThatCanBeNamedKeptInAConstantAndRoundTripped() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            final Codec<Greeting> named = GREETING;
            final Greeting greeting = new Greeting("ada");

            named.encode(PacketBuffer.wrapping(frame), greeting);

            assertThat(named.decode(PacketBuffer.wrapping(frame))).isEqualTo(greeting);
        } finally {
            frame.release();
        }
    }

    @Test
    void refusesAStringLongerThanTheDecodersOwnLimitBecauseTheLimitIsTheDecodersToKeep() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(frame).writeString("a".repeat(LARGEST_TEXT + 1));

            assertThatThrownBy(() -> GREETING.decode(PacketBuffer.wrapping(frame)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("this read accepts " + LARGEST_TEXT + " at most");
        } finally {
            frame.release();
        }
    }

    @Test
    void reportsTheExactTypeItWasBuiltForThroughBoundRatherThanThroughItsOwnClassFile() {
        assertThat(GREETING)
                .as("the class file every call to Codec.decoding compiles into is shared and generic, "
                        + "so only the instance itself, through Bound, can say what it decodes")
                .isInstanceOf(Bound.class);

        assertThat(((Bound<?>) GREETING).decodedType()).isEqualTo(Greeting.class);
    }

    @Test
    void namesTheDecodedTypeInItsOwnToStringRatherThanTheDefaultIdentityHash() {
        assertThat(GREETING.toString())
                .contains(Greeting.class.getName())
                .doesNotContain("@");
    }

    @Test
    void buildsAPacketsCodecFromItsDecodeHalfAloneWithTheEncodeHalfTakenFromThePacketsOwnWrite() {
        final ByteBuf frame = Unpooled.buffer();
        try {
            final AtomicInteger writes = new AtomicInteger();
            final Codec<CountingPacket> codec =
                    Codec.decoding(CountingPacket.class, buffer -> new CountingPacket(writes));

            codec.encode(PacketBuffer.wrapping(frame), new CountingPacket(writes));

            assertThat(writes)
                    .as("the packet is a Packet, not merely a Writable, and encode still runs "
                            + "nothing but the packet's own write")
                    .hasValue(1);
        } finally {
            frame.release();
        }
    }

    private record Greeting(@NotNull String text) implements Writable {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            buffer.writeString(this.text);
        }
    }

    private record CountingWritable(@NotNull AtomicInteger writes) implements Writable {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            this.writes.incrementAndGet();
        }
    }

    private interface CountingListener extends PacketListener {
    }

    private record CountingPacket(@NotNull AtomicInteger writes) implements Packet<CountingListener> {

        @Override
        public void write(final @NotNull PacketBuffer buffer) {
            this.writes.incrementAndGet();
        }

        @Override
        public void handle(final @NotNull CountingListener listener) {
        }
    }
}
