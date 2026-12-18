package de.splatgames.aether.connex.codec;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What each codec refuses, and which of the two error families it refuses it in.
 *
 * <p>The limits come first. A codec over a length-bearing value is handed its maximum when it is
 * built, so the tests that matter are the ones proving the maximum is really the bound a decode
 * enforces and that a maximum which bounds nothing cannot be handed over in the first place.
 *
 * <p>The rest pins the distinctions this module would otherwise be free to lose: an encode-side
 * mistake stays an {@link IllegalArgumentException} rather than becoming a violation the peer gets
 * blamed for, and the fixed-width, plain and zig-zag encodings of a number stay three different
 * things.
 */
class CodecsTest {

    // --- The limits ---------------------------------------------------------------------------------

    @Test
    void aStringCodecCannotBeBuiltWithAMaximumThatBoundsNothing() {
        assertThatThrownBy(() -> Codecs.string(0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxBytes")
                .hasMessageContaining("greater than zero");
    }

    @Test
    void aByteArrayCodecCannotBeBuiltWithANegativeMaximum() {
        assertThatThrownBy(() -> Codecs.byteArray(-1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxLength")
                .hasMessageContaining("greater than zero");
    }

    @Test
    void aStringLongerThanItsCodecsMaximumIsRefusedAsAViolationRatherThanRead() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeString("a string of rather more than sixteen bytes");

            assertThatThrownBy(() -> Codecs.string(16).decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2003");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aByteArrayLongerThanItsCodecsMaximumIsRefusedAsAViolationRatherThanAllocated() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeByteArray(new byte[64]);

            assertThatThrownBy(() -> Codecs.byteArray(16).decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2003");
        } finally {
            bytes.release();
        }
    }

    @Test
    void twoStringCodecsEnforceTheirOwnMaximumsRatherThanASharedOne() {
        final byte[] encoded = encodedBy(Codecs.string(64), "the same twenty-five bytes");

        final ByteBuf forTheWiderCodec = Unpooled.wrappedBuffer(encoded);
        final ByteBuf forTheNarrowerCodec = Unpooled.wrappedBuffer(encoded);
        try {
            assertThat(Codecs.string(64).decode(PacketBuffer.wrapping(forTheWiderCodec)))
                    .isEqualTo("the same twenty-five bytes");
            assertThatThrownBy(() -> Codecs.string(8).decode(PacketBuffer.wrapping(forTheNarrowerCodec)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2003");
        } finally {
            forTheWiderCodec.release();
            forTheNarrowerCodec.release();
        }
    }

    @Test
    void aStringCodecWritesAValueThatPassesItsCharacterCountCheckButNotItsByteMaximumAndThenRefusesToReadItBack() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final Codec<String> narrow = Codecs.string(4);
            final String twoWideCharacters = "你好";

            narrow.encode(PacketBuffer.wrapping(bytes), twoWideCharacters);

            assertThat(bytes.readableBytes()).isGreaterThan(4);
            assertThatThrownBy(() -> narrow.decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2003");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aStringCodecRefusesToEncodeAValueLongerThanItsMaximumInCharactersAlone() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> Codecs.string(4).encode(PacketBuffer.wrapping(bytes), "far longer than four"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .isNotInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("4");
            assertThat(bytes.readableBytes()).as("a refused encode writes nothing").isZero();
        } finally {
            bytes.release();
        }
    }

    @Test
    void aByteArrayCodecRefusesToEncodeAnArrayLongerThanItsMaximum() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> Codecs.byteArray(16).encode(PacketBuffer.wrapping(bytes), new byte[64]))
                    .isInstanceOf(IllegalArgumentException.class)
                    .isNotInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("64")
                    .hasMessageContaining("16");
            assertThat(bytes.readableBytes()).as("a refused encode writes nothing").isZero();
        } finally {
            bytes.release();
        }
    }

    // --- The wire format's own cap on a bounded factory's maximum ------------------------------------

    @Test
    void aStringCodecCannotBeBuiltWithAMaximumTheThreeByteLengthPrefixCanNeverDeclare() {
        assertThatThrownBy(() -> Codecs.string(2_097_152))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2097151");
    }

    @Test
    void aByteArrayCodecCannotBeBuiltWithAMaximumTheThreeByteLengthPrefixCanNeverDeclare() {
        assertThatThrownBy(() -> Codecs.byteArray(3_000_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("2097151");
    }

    @Test
    void aStringCodecCanBeBuiltWithExactlyTheThreeByteLengthPrefixesMaximum() {
        assertThat(Codecs.string(2_097_151)).isNotNull();
    }

    // --- The enum codec's own bound is its type ---------------------------------------------------------

    @Test
    void anEnumCodecOverATypeThatDeclaresNoConstantsBuildsSuccessfullyAndIsRefusedAtDecodeInstead() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarInt(0);

            final Codec<NoConstants> codec = Codecs.enumConstant(NoConstants.class);

            assertThatThrownBy(() -> codec.decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2006");
        } finally {
            bytes.release();
        }
    }

    @Test
    void anEnumCodecCannotBeBuiltOverTheClassOfAConstantWithABodyAndSaysWhatToPassInstead() {
        @SuppressWarnings({"unchecked", "rawtypes"})
        final Class<Bodied> theAnonymousSubclass = (Class) Bodied.WITH_A_BODY.getClass();

        assertThatThrownBy(() -> Codecs.enumConstant(theAnonymousSubclass))
                .isInstanceOf(IllegalArgumentException.class)
                .isNotInstanceOf(ProtocolViolationException.class)
                .hasMessageContaining("getDeclaringClass()");
    }

    @Test
    void anOrdinalThatNamesNoConstantIsRefusedAsAViolation() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarInt(9);

            assertThatThrownBy(() -> Codecs.enumConstant(Bodied.class).decode(PacketBuffer.wrapping(bytes)))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2006");
        } finally {
            bytes.release();
        }
    }

    // --- The families, and the three encodings of a number ------------------------------------------------

    @Test
    void aValueOutsideAVarIntsRangeIsTheCallersMistakeAndNotThePeersMisbehavior() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> Codecs.VAR_INT.encode(PacketBuffer.wrapping(bytes), -1))
                    .isInstanceOf(IllegalArgumentException.class)
                    .isNotInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("writeVarIntZigZag");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aFixedWidthIntCostsFourBytesWhereTheSameValueAsAVarIntCostsOne() {
        assertThat(encodedBy(Codecs.INT, 1)).hasSize(4);
        assertThat(encodedBy(Codecs.VAR_INT, 1)).hasSize(1);
    }

    @Test
    void theSameNumberEncodesToDifferentBytesAsAVarIntAndAsAZigZagVarInt() {
        assertThat(encodedBy(Codecs.VAR_INT, 1)).isNotEqualTo(encodedBy(Codecs.VAR_INT_ZIG_ZAG, 1));
        assertThat(encodedBy(Codecs.VAR_LONG, 1L)).isNotEqualTo(encodedBy(Codecs.VAR_LONG_ZIG_ZAG, 1L));
    }

    // --- The two documented NullPointerException paths, which are not the same path --------------------

    @Test
    void encodeWithANullBufferThrowsNullPointerException() {
        assertThatThrownBy(() -> Codecs.BOOLEAN.encode(null, true))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void decodeWithANullBufferThrowsNullPointerException() {
        assertThatThrownBy(() -> Codecs.BOOLEAN.decode(null))
                .isInstanceOf(NullPointerException.class);
    }

    @Test
    void encodeWithANullValueOnAnEnumCodecNamesTheArgumentThroughAnExplicitCheck() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> Codecs.enumConstant(Bodied.class).encode(PacketBuffer.wrapping(bytes), null))
                    .isInstanceOf(NullPointerException.class)
                    .hasMessageContaining("value");
        } finally {
            bytes.release();
        }
    }

    @Test
    void encodeWithANullValueOnABoxedPrimitiveCodecThrowsNullPointerExceptionOnUnboxing() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> Codecs.BOOLEAN.encode(PacketBuffer.wrapping(bytes), null))
                    .isInstanceOf(NullPointerException.class);
        } finally {
            bytes.release();
        }
    }

    // --- Helpers -------------------------------------------------------------------------------------------

    private static <T> byte[] encodedBy(final Codec<T> codec, final T value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            codec.encode(PacketBuffer.wrapping(bytes), value);
            final byte[] copy = new byte[bytes.readableBytes()];
            bytes.getBytes(bytes.readerIndex(), copy);
            return copy;
        } finally {
            bytes.release();
        }
    }

    /**
     * An enum that declares nothing, which is the degenerate case the enum codec now builds
     * successfully over and refuses only when it first reads, leaving {@code AC2006} the one place
     * that reports it.
     */
    private enum NoConstants {
    }

    /**
     * An enum with a constant that has a body, so that {@code getClass()} on that constant reports an
     * anonymous subclass rather than the enum type.
     */
    private enum Bodied {

        PLAIN,

        WITH_A_BODY {
            @Override
            String label() {
                return "bodied";
            }
        };

        String label() {
            return "plain";
        }
    }
}
