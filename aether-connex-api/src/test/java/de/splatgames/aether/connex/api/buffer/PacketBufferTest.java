package de.splatgames.aether.connex.api.buffer;

import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.WrappedByteBuf;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * What the buffer does with input a peer chose.
 *
 * <p>The negative cases come first and outnumber the positive ones, because the property worth
 * proving is not that a small value is read back but that a large one never becomes an allocation.
 */
class PacketBufferTest {

    /**
     * Every read this class sweeps malformed input across. The maximum on the two bounded reads is
     * deliberately small: a limit that is never reached proves nothing.
     */
    private static final List<NamedRead> READS = List.of(
            new NamedRead("readBoolean", PacketBuffer::readBoolean),
            new NamedRead("readByte", PacketBuffer::readByte),
            new NamedRead("readShort", PacketBuffer::readShort),
            new NamedRead("readInt", PacketBuffer::readInt),
            new NamedRead("readLong", PacketBuffer::readLong),
            new NamedRead("readFloat", PacketBuffer::readFloat),
            new NamedRead("readDouble", PacketBuffer::readDouble),
            new NamedRead("readVarInt", PacketBuffer::readVarInt),
            new NamedRead("readVarIntIfComplete", PacketBuffer::readVarIntIfComplete),
            new NamedRead("readVarIntZigZag", PacketBuffer::readVarIntZigZag),
            new NamedRead("readVarLong", PacketBuffer::readVarLong),
            new NamedRead("readVarLongZigZag", PacketBuffer::readVarLongZigZag),
            new NamedRead("readString", buffer -> buffer.readString(16)),
            new NamedRead("readByteArray", buffer -> buffer.readByteArray(16)),
            new NamedRead("readEnum", buffer -> buffer.readEnum(PacketDirection.class)));

    // --- The limit is checked before the allocation -------------------------------------------

    @Test
    void readingAByteArrayLongerThanItsLimitNeverReachesTheBulkCopy() {
        // This proves the copy the array would need never ran - it does not, by itself, prove the
        // array was never allocated: a limit check placed after the allocation but before the copy
        // would leave this assertion green too. The allocation itself is what the test below observes.
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 2_097_151);
            final CopyCountingByteBuf counting = new CopyCountingByteBuf(bytes);

            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(counting).readByteArray(16));

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.LENGTH_EXCEEDS_LIMIT);
            assertThat(counting.bulkReads()).isZero();
            assertThat(bytes.readerIndex()).isEqualTo(3);
        } finally {
            bytes.release();
        }
    }

    @Test
    void readingAStringLongerThanItsLimitNeverReachesTheBulkCopy() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 2_097_151);
            final CopyCountingByteBuf counting = new CopyCountingByteBuf(bytes);

            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(counting).readString(16));

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.LENGTH_EXCEEDS_LIMIT);
            assertThat(counting.bulkReads()).isZero();
        } finally {
            bytes.release();
        }
    }

    @Test
    void theCounterTheTwoTestsAboveRelyOnDoesSeeACopyWhenOneActuallyHappens() {
        // Without this, the two assertions that the counter stayed at zero would pass just as well
        // against a decorator that counts nothing.
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 4);
            bytes.writeZero(4);
            final CopyCountingByteBuf counting = new CopyCountingByteBuf(bytes);

            assertThat(PacketBuffer.wrapping(counting).readByteArray(16)).hasSize(4);
            assertThat(counting.bulkReads()).isEqualTo(1);
        } finally {
            bytes.release();
        }
    }

    @Test
    void readingByteArraysLongerThanTheirLimitNeverAllocatesArraysSizedToTheDeclaredLength() {
        // The copy counter above cannot tell "the array was never allocated" from "the array was
        // allocated, then the limit check ran, then the copy never happened" - a limit check moved to
        // between the allocation and the copy leaves that counter at zero either way. This observes
        // the allocation itself, by its effect on the heap, rather than by a side effect a moved check
        // would still avoid. A single 2,097,151-byte array is too small a one-off to tell apart from
        // ordinary allocation noise, which is why the read repeats: two hundred of them is a
        // difference no plausible garbage collection pause explains away.
        assertOversizedLengthNeverAllocatesTheDeclaredLength(buffer -> buffer.readByteArray(16));
    }

    @Test
    void readingStringsLongerThanTheirLimitNeverAllocatesArraysSizedToTheDeclaredLength() {
        assertOversizedLengthNeverAllocatesTheDeclaredLength(buffer -> buffer.readString(16));
    }

    @Test
    void readingAByteArrayOneByteOverItsLimitIsRefused() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 17);
            bytes.writeZero(17);

            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).readByteArray(16))
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2003")
                    .hasMessageContaining("accepts 16 at most");
        } finally {
            bytes.release();
        }
    }

    @Test
    void readingAByteArrayExactlyAtItsLimitIsAllowed() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 16);
            bytes.writeZero(16);

            assertThat(PacketBuffer.wrapping(bytes).readByteArray(16)).hasSize(16);
        } finally {
            bytes.release();
        }
    }

    @Test
    void aMaximumOfZeroIsRefusedAsAMistakeInTheCallerRatherThanAsAViolation() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).readString(0))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("must be greater than zero");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aNegativeMaximumIsRefusedBeforeAnyByteIsRead() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 1);
            bytes.writeByte('a');

            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).readByteArray(-1))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("must be greater than zero");
            assertThat(bytes.readerIndex()).isZero();
        } finally {
            bytes.release();
        }
    }

    // --- The byte-count caps -------------------------------------------------------------------

    @Test
    void aVarIntSpanningAFourthByteIsRejectedOnTheCountOfBytesRatherThanOnItsValue() {
        // 0x80 0x80 0x80 0x00 is the five-bit-per-byte shape a 32-bit VarInt would use elsewhere. It
        // decodes to zero, so no test on the accumulated value could ever notice it.
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{
                (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x00});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarInt());

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG);
            assertThat(violation).hasMessageContaining("A VarInt spans at most 3 bytes");
            assertThat(bytes.readerIndex()).isEqualTo(3);
        } finally {
            bytes.release();
        }
    }

    @Test
    void aVarLongSpanningAnEleventhByteIsRejected() {
        final byte[] eleven = new byte[11];
        Arrays.fill(eleven, (byte) 0x80);
        eleven[10] = 0x00;
        final ByteBuf bytes = Unpooled.wrappedBuffer(eleven);
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarLong());

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG);
            assertThat(violation).hasMessageContaining("A VarLong spans at most 10 bytes");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aVarLongWhoseTenthByteCarriesBitsPastSixtyFourIsRejectedRatherThanHavingThemDropped() {
        // Payload 0x02 on the tenth byte would be shifted to bit 64, which falls off the top of a
        // long with no exception and no warning. The bits are gone before any comparison could run.
        final byte[] tenth = new byte[10];
        Arrays.fill(tenth, (byte) 0x80);
        tenth[9] = 0x02;
        final ByteBuf bytes = Unpooled.wrappedBuffer(tenth);
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarLong());

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.VAR_LONG_OUT_OF_RANGE);
            assertThat(violation).hasMessageContaining("wider than 64 bits");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aVarLongWhoseTenthByteCarriesOnlyBitSixtyThreeIsAccepted() {
        final byte[] tenth = new byte[10];
        Arrays.fill(tenth, (byte) 0x80);
        tenth[9] = 0x01;
        final ByteBuf bytes = Unpooled.wrappedBuffer(tenth);
        try {
            assertThat(PacketBuffer.wrapping(bytes).readVarLong()).isEqualTo(Long.MIN_VALUE);
        } finally {
            bytes.release();
        }
    }

    // --- Canonicity ----------------------------------------------------------------------------

    @Test
    void aVarIntPaddedWithAZeroPayloadByteIsRejectedEvenThoughItDecodesToASmallValue() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x81, 0x00});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarInt());

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL);
            assertThat(violation)
                    .hasMessageContaining("A VarInt was encoded in 2 bytes but its value needs 1");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aVarIntEncodingZeroInTwoBytesIsRejected() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x80, 0x00});
        try {
            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).readVarInt())
                    .isInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("AC2001");
        } finally {
            bytes.release();
        }
    }

    @Test
    void aVarLongPaddedWithAZeroPayloadByteIsRejected() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x81, 0x00});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarLong());

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL);
        } finally {
            bytes.release();
        }
    }

    @Test
    void theOnlyTwoBytesABooleanIsReadFromAreZeroAndOne() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{0x00, 0x01});
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);

            assertThat(buffer.readBoolean()).isFalse();
            assertThat(buffer.readBoolean()).isTrue();
        } finally {
            bytes.release();
        }
    }

    @Test
    void aBooleanEncodedAsAnythingButZeroOrOneIsRejectedWithItsCode() {
        for (int encoded = 2; encoded < 256; encoded++) {
            final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) encoded});
            try {
                final Throwable rejected = catchThrowable(() -> PacketBuffer.wrapping(bytes).readBoolean());

                assertThat(rejected)
                        .as("the byte %d is not an encoding of true", encoded)
                        .isInstanceOf(ProtocolViolationException.class)
                        .hasMessageContaining("AC2010");
            } finally {
                bytes.release();
            }
        }
    }

    // --- Malformed input raises only a violation ------------------------------------------------

    @ParameterizedTest(name = "{0}")
    @MethodSource("malformedInput")
    void malformedInputRaisesOnlyAProtocolViolationFromEveryRead(final String description,
                                                                 final byte[] malformed) {
        final List<String> outcomes = new ArrayList<>();
        for (final NamedRead read : READS) {
            outcomes.add(read.name() + " " + outcomeOf(read, malformed));
        }

        assertThat(outcomes).allSatisfy(outcome ->
                assertThat(outcome).doesNotContain("escaped as"));
        assertThat(outcomes).anySatisfy(outcome ->
                assertThat(outcome).contains("rejected"));
    }

    static Stream<Arguments> malformedInput() {
        return Stream.of(
                Arguments.of("nothing at all", new byte[0]),
                Arguments.of("a single continuation byte", new byte[]{(byte) 0x80}),
                Arguments.of("three continuation bytes", new byte[]{
                        (byte) 0x80, (byte) 0x80, (byte) 0x80}),
                Arguments.of("twelve bytes with every bit set", filled(12, (byte) 0xFF)),
                Arguments.of("a padded zero", new byte[]{(byte) 0x80, 0x00}),
                Arguments.of("the largest length a VarInt can name", new byte[]{
                        (byte) 0xFF, (byte) 0xFF, 0x7F}),
                Arguments.of("a length of 127 with no payload behind it", new byte[]{0x7F}),
                Arguments.of("two bytes that are not valid UTF-8", new byte[]{
                        0x02, (byte) 0xC3, 0x28}),
                Arguments.of("a lone continuation byte claimed as a one-byte string", new byte[]{
                        0x01, (byte) 0xFF}),
                Arguments.of("a truncated fixed-width value", new byte[]{0x01, 0x02, 0x03}));
    }

    @Test
    void aStringWhoseBytesAreNotValidUtf8IsRejectedRatherThanDecodedWithReplacementCharacters() {
        // 0xC3 announces a two-byte sequence and 0x28 is not a continuation byte. A lenient decoder
        // yields U+FFFD here, which would map many different byte sequences onto one string.
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{0x02, (byte) 0xC3, 0x28});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readString(16));

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.STRING_NOT_VALID_UTF_8);
            assertThat(violation.getCause()).isNotNull();
        } finally {
            bytes.release();
        }
    }

    @Test
    void aStringDeclaringMoreBytesThanTheBufferHoldsIsRejectedAsAnUnderrunAndNotAsAnIndexError() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 8);
            bytes.writeBytes("ab".getBytes(StandardCharsets.UTF_8));

            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readString(16));

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.BUFFER_UNDERRUN);
        } finally {
            bytes.release();
        }
    }

    @Test
    void readingAnIntFromAnEmptyBufferIsAViolationAndNotAnIndexOutOfBoundsException() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).readInt())
                    .isInstanceOf(ProtocolViolationException.class)
                    .isNotInstanceOf(IndexOutOfBoundsException.class)
                    .hasMessageContaining("an int needs 4");
        } finally {
            bytes.release();
        }
    }

    // --- A length prefix whose bytes may still be arriving ---------------------------------------

    @Test
    void aVarIntWhoseRemainingBytesHaveNotArrivedIsRefusedWhereNoMoreBytesAreComing() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x80});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarInt());

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.BUFFER_UNDERRUN);
            assertThat(violation)
                    .hasMessageContaining("The buffer holds 0 readable bytes, but a VarInt needs 1");
            assertThat(bytes.readerIndex()).as("the refusal stands where the encoding ran out").isOne();
        } finally {
            bytes.release();
        }
    }

    @Test
    void aVarIntWhoseRemainingBytesHaveNotArrivedIsAnsweredAsIncompleteWhereMoreBytesMayCome() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x80});
        try {
            assertThat(PacketBuffer.wrapping(bytes).readVarIntIfComplete())
                    .isEqualTo(PacketBuffer.VAR_INT_INCOMPLETE);
        } finally {
            bytes.release();
        }
    }

    @Test
    void anEmptyBufferIsAnsweredAsIncompleteWhereMoreBytesMayCome() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThat(PacketBuffer.wrapping(bytes).readVarIntIfComplete())
                    .isEqualTo(PacketBuffer.VAR_INT_INCOMPLETE);
        } finally {
            bytes.release();
        }
    }

    @Test
    void anIncompleteAnswerLeavesEveryByteItLookedAtWhereItFoundIt() {
        // Two bytes are already read, so a reader index restored to zero would pass by accident.
        final ByteBuf bytes = Unpooled.buffer()
                .writeBytes(new byte[]{1, 2})
                .skipBytes(2)
                .writeBytes(new byte[]{(byte) 0x80, (byte) 0x80});
        try {
            assertThat(PacketBuffer.wrapping(bytes).readVarIntIfComplete())
                    .isEqualTo(PacketBuffer.VAR_INT_INCOMPLETE);
            assertThat(bytes.readerIndex()).isEqualTo(2);
            assertThat(bytes.readableBytes()).isEqualTo(2);
        } finally {
            bytes.release();
        }
    }

    @Test
    void aVarIntThatReachesAFourthByteIsRefusedWhetherOrNotMoreBytesMayCome() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{
                (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x00});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarIntIfComplete());

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG);
            assertThat(violation).hasMessageContaining("A VarInt spans at most 3 bytes");
            assertThat(bytes.readerIndex()).as("the fourth byte is never read").isEqualTo(3);
        } finally {
            bytes.release();
        }
    }

    @Test
    void aVarIntSpelledInMoreBytesThanItsValueNeedsIsRefusedWhetherOrNotMoreBytesMayCome() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x81, 0x00});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarIntIfComplete());

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL);
            assertThat(violation)
                    .hasMessageContaining("A VarInt was encoded in 2 bytes but its value needs 1");
            assertThat(bytes.readerIndex())
                    .as("a malformed refusal stands where the encoding was refused, not back at the "
                            + "start the way an incomplete answer rewinds")
                    .isEqualTo(2);
        } finally {
            bytes.release();
        }
    }

    @Test
    void aCompleteVarIntReadsTheSameValueAndConsumesTheSameBytesWhetherOrNotMoreBytesMayCome() {
        for (final int value : new int[]{0, 1, 127, 128, 16_383, 16_384, 2_097_151}) {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                writeRawVarInt(bytes, value);
                final int consumed = bytes.readableBytes();

                final int throwing = PacketBuffer.wrapping(bytes).readVarInt();
                bytes.readerIndex(0);
                final int answering = PacketBuffer.wrapping(bytes).readVarIntIfComplete();

                assertThat(answering).as("value %d", value).isEqualTo(throwing).isEqualTo(value);
                assertThat(bytes.readerIndex()).as("value %d", value).isEqualTo(consumed);
            } finally {
                bytes.release();
            }
        }
    }

    @Test
    void noLengthAPeerCanSpellDecodesToTheIncompleteAnswer() {
        final ByteBuf bytes = Unpooled.buffer(4);
        int lowest = Integer.MAX_VALUE;
        try {
            for (int value = 0; value <= 2_097_151; value++) {
                bytes.clear();
                writeRawVarInt(bytes, value);
                lowest = Math.min(lowest, PacketBuffer.wrapping(bytes).readVarIntIfComplete());
            }
        } finally {
            bytes.release();
        }

        assertThat(lowest)
                .as("every length a three-byte prefix can spell was read, and the smallest is not the signal")
                .isZero();
    }

    @Test
    void threeDistinctByteSequencesAllAnswerIncompleteHavingConsumedNothingAndNoneCanBeWrittenBack() {
        // The class-level canonicity claim is scoped to a decode: an incomplete answer decodes
        // nothing, so these three different byte sequences sharing one answer is not a counterexample
        // to it. writeVarInt refuses the sentinel outright, which is why there is no write to pair any
        // of them with.
        for (final byte[] bytes : new byte[][]{{}, {(byte) 0x80}, {(byte) 0x80, (byte) 0x80}}) {
            final ByteBuf incomplete = Unpooled.wrappedBuffer(bytes);
            try {
                assertThat(PacketBuffer.wrapping(incomplete).readVarIntIfComplete())
                        .as("bytes %s", Arrays.toString(bytes))
                        .isEqualTo(PacketBuffer.VAR_INT_INCOMPLETE);
                assertThat(incomplete.readerIndex())
                        .as("bytes %s", Arrays.toString(bytes))
                        .isZero();
            } finally {
                incomplete.release();
            }
        }

        final ByteBuf sink = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> PacketBuffer.wrapping(sink).writeVarInt(PacketBuffer.VAR_INT_INCOMPLETE))
                    .isInstanceOf(IllegalArgumentException.class);
        } finally {
            sink.release();
        }
    }

    // --- Enums ----------------------------------------------------------------------------------

    @Test
    void anOrdinalThatNamesNoConstantIsRejectedBeforeItIndexesTheConstantArray() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 9);

            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readEnum(PacketDirection.class));

            assertThat(violation).isNotNull();
            assertThat(violation.code()).isEqualTo(Diagnostics.UNKNOWN_ENUM_CONSTANT);
            assertThat(violation)
                    .hasMessageContaining("Ordinal 9 names no constant of PacketDirection");
        } finally {
            bytes.release();
        }
    }

    @Test
    void readingAnEnumThatDeclaresNoConstantsIsThePeersViolationAndNotTheCallersMistake() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 0);

            final Throwable thrown =
                    catchThrowable(() -> PacketBuffer.wrapping(bytes).readEnum(NoConstants.class));

            assertThat(thrown)
                    .isInstanceOf(ProtocolViolationException.class)
                    .isNotInstanceOf(IllegalArgumentException.class);
            assertThat(((ProtocolViolationException) thrown).code())
                    .isEqualTo(Diagnostics.UNKNOWN_ENUM_CONSTANT);
        } finally {
            bytes.release();
        }
    }

    @Test
    void readingAnEnumOfATypeThatIsNotAnEnumIsTheCallersMistakeAndNotThePeersViolation() {
        @SuppressWarnings({"unchecked", "rawtypes"})
        final Class<Bodied> theAnonymousSubclass = (Class) Bodied.WITH_A_BODY.getClass();
        final ByteBuf bytes = Unpooled.buffer();
        try {
            writeRawVarInt(bytes, 0);

            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).readEnum(theAnonymousSubclass))
                    .isInstanceOf(IllegalArgumentException.class)
                    .isNotInstanceOf(ProtocolViolationException.class)
                    .hasMessageContaining("is not itself an enum type")
                    .hasMessageContaining("getDeclaringClass()");
        } finally {
            bytes.release();
        }
    }

    @Test
    void readingTheSameEnumTypeRepeatedlyReusesOneConstantArrayRatherThanCloningItEveryTime()
            throws ReflectiveOperationException {
        // Class.getEnumConstants() hands out a fresh clone on every call. readEnum(Class) is a
        // per-packet read, so this is the one place in this unit where the rule against allocating on
        // the per-packet path actually bites - this proves the cache readEnum relies on, not merely
        // that two reads decode the same value.
        final Field field = PacketBuffer.class.getDeclaredField("ENUM_CONSTANTS");
        field.setAccessible(true);
        final ClassValue<?> cache = (ClassValue<?>) field.get(null);

        final Object first = cache.get(PacketDirection.class);
        final Object second = cache.get(PacketDirection.class);

        assertThat(first).isSameAs(second);
    }

    @Test
    void aStringWhoseCodePointNeedsFourUtf8BytesSurvivesTheRoundTrip() {
        // A surrogate pair is one code point in four UTF-8 bytes. The property test's generator
        // stops at three, so the four-byte case is pinned here.
        final String astral = "a\uD83D\uDE80b";
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeString(astral);

            assertThat(PacketBuffer.wrapping(bytes).readString(16)).isEqualTo(astral);
        } finally {
            bytes.release();
        }
    }

    @Test
    void anEmptyStringSurvivesTheRoundTripAndCostsOneByte() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeString("");

            assertThat(bytes.readableBytes()).isEqualTo(1);
            assertThat(PacketBuffer.wrapping(bytes).readString(16)).isEmpty();
        } finally {
            bytes.release();
        }
    }

    @Test
    void anEnumSurvivesTheRoundTrip() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeEnum(PacketDirection.TO_INITIATOR);

            assertThat(PacketBuffer.wrapping(bytes).readEnum(PacketDirection.class))
                    .isEqualTo(PacketDirection.TO_INITIATOR);
        } finally {
            bytes.release();
        }
    }

    // --- Violations raised here name no packet --------------------------------------------------

    @Test
    void aViolationRaisedFromABoundedReadCarriesNoPhaseNoDirectionAndNoPacketId() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{
                (byte) 0x80, (byte) 0x80, (byte) 0x80, 0x00});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarInt());

            assertThat(violation).isNotNull();
            assertThat(violation.context()).isEmpty();
        } finally {
            bytes.release();
        }
    }

    @Test
    void aViolationRaisedFromABoundedReadEndsAfterItsSentenceRatherThanNamingAPlaceholder() {
        final ByteBuf bytes = Unpooled.wrappedBuffer(new byte[]{(byte) 0x81, 0x00});
        try {
            final ProtocolViolationException violation = catchThrowableOfType(
                    ProtocolViolationException.class,
                    () -> PacketBuffer.wrapping(bytes).readVarInt());

            assertThat(violation).isNotNull();
            assertThat(violation).hasMessage("AC2001 A VarInt was encoded in 2 bytes but its value "
                    + "needs 1, and every value has exactly one encoding.");
            assertThat(violation.getMessage()).doesNotContain("phase", "packet id", "unknown", "-1");
        } finally {
            bytes.release();
        }
    }

    // --- Writes reject what their reader would refuse -------------------------------------------

    @Test
    void writingANegativeValueAsAPlainVarIntIsRefusedRatherThanEmittingFiveBytes() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).writeVarInt(-1))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("Use writeVarIntZigZag");
            assertThat(bytes.readableBytes()).isZero();
        } finally {
            bytes.release();
        }
    }

    @Test
    void writingAValueAboveThePlainVarIntRangeIsRefused() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).writeVarInt(2_097_152))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("spans 0 to 2097151");
        } finally {
            bytes.release();
        }
    }

    @Test
    void writingAValueOutsideTheZigZagVarIntRangeIsRefused() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).writeVarIntZigZag(1_048_576))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("spans -1048576 to 1048575");
        } finally {
            bytes.release();
        }
    }

    @Test
    void writingAStringWithAnUnpairedSurrogateIsRefusedRatherThanSubstitutingAQuestionMark() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            assertThatThrownBy(() -> PacketBuffer.wrapping(bytes).writeString("broken \uD800 here"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("well-formed UTF-16");
            assertThat(bytes.readableBytes()).isZero();
        } finally {
            bytes.release();
        }
    }

    @Test
    void aPlainVarIntIsWrittenInTheFewestBytesItsValueNeeds() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);

            buffer.writeVarInt(0);
            buffer.writeVarInt(127);
            buffer.writeVarInt(128);
            buffer.writeVarInt(16_383);
            buffer.writeVarInt(16_384);

            assertThat(bytes.readableBytes()).isEqualTo(1 + 1 + 2 + 2 + 3);
        } finally {
            bytes.release();
        }
    }

    // --- The view never owns the buffer ----------------------------------------------------------

    @Test
    void theViewNeitherRetainsNorReleasesTheBufferItWraps() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);

            buffer.writeVarInt(1);
            buffer.readVarInt();

            assertThat(bytes.refCnt()).isEqualTo(1);
        } finally {
            assertThat(bytes.release()).isTrue();
        }
    }

    @Test
    void wrappingNothingIsRefused() {
        assertThatThrownBy(() -> PacketBuffer.wrapping(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("buffer");
    }

    // --- Helpers ---------------------------------------------------------------------------------

    /**
     * A single 2,097,151-byte array is not a safe threshold on its own - ordinary JVM bookkeeping can
     * account for a difference that size across one call. Two hundred of them, roughly 400 MB, is not
     * something incidental allocation explains, which is what makes the generous threshold below a
     * meaningful assertion rather than one that only happens to pass today.
     */
    private static void assertOversizedLengthNeverAllocatesTheDeclaredLength(final Read read) {
        final int iterations = 200;
        final Runtime runtime = Runtime.getRuntime();
        runtime.gc();
        final long before = runtime.totalMemory() - runtime.freeMemory();

        for (int iteration = 0; iteration < iterations; iteration++) {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                writeRawVarInt(bytes, 2_097_151);
                final ProtocolViolationException violation = catchThrowableOfType(
                        ProtocolViolationException.class,
                        () -> read.from(PacketBuffer.wrapping(bytes)));
                assertThat(violation).isNotNull();
                assertThat(violation.code()).isEqualTo(Diagnostics.LENGTH_EXCEEDS_LIMIT);
            } finally {
                bytes.release();
            }
        }

        runtime.gc();
        final long after = runtime.totalMemory() - runtime.freeMemory();
        // Two hundred 2,097,151-byte arrays would be roughly 400 MB; this stays a fraction of that.
        assertThat(after - before).isLessThan(40_000_000L);
    }

    private static String outcomeOf(final NamedRead read, final byte[] malformed) {
        final ByteBuf bytes = Unpooled.wrappedBuffer(malformed.clone());
        try {
            final Throwable thrown = catchThrowable(() -> read.run(PacketBuffer.wrapping(bytes)));
            if (thrown == null) {
                return "decoded";
            }
            if (thrown instanceof ProtocolViolationException) {
                return "rejected";
            }
            return "escaped as " + thrown.getClass().getName();
        } finally {
            bytes.release();
        }
    }

    /**
     * Builds a length prefix without going through the class under test.
     */
    private static void writeRawVarInt(final ByteBuf target, final int value) {
        int remaining = value;
        while ((remaining & ~0x7F) != 0) {
            target.writeByte((remaining & 0x7F) | 0x80);
            remaining >>>= 7;
        }
        target.writeByte(remaining);
    }

    private static byte[] filled(final int length, final byte value) {
        final byte[] bytes = new byte[length];
        Arrays.fill(bytes, value);
        return bytes;
    }

    /**
     * An enum that declares nothing. Legal, useless, and the case whose ordinal is always outside the
     * range of constants the type has.
     */
    private enum NoConstants {
    }

    /**
     * An enum with a constant that has a body, so that {@code WITH_A_BODY.getClass()} is an anonymous
     * subclass rather than this type and {@link Class#getEnumConstants()} answers {@code null} for it.
     */
    private enum Bodied {

        WITH_A_BODY {
            @Override
            String describe() {
                return "a constant with a body";
            }
        };

        abstract String describe();
    }

    /**
     * Named so that a sweep over every read says which one misbehaved.
     */
    private record NamedRead(String name, Read read) {

        void run(final PacketBuffer buffer) {
            this.read.from(buffer);
        }
    }

    /**
     * A read taking nothing but the buffer, so that the two bounded reads can appear in the same
     * list as the unbounded ones with their maximum already chosen.
     */
    @FunctionalInterface
    private interface Read {

        void from(PacketBuffer buffer);
    }

    /**
     * Counts the bulk copies out of the wrapped buffer, which is how a test observes that an oversized
     * array was never filled. This says nothing about whether the array was allocated: a limit check
     * moved between the allocation and the copy would leave this counter at zero as well.
     * {@link #assertOversizedLengthNeverAllocatesTheDeclaredLength(Read)} is what actually observes
     * the allocation itself.
     */
    private static final class CopyCountingByteBuf extends WrappedByteBuf {

        private int bulkReads;

        CopyCountingByteBuf(final ByteBuf delegate) {
            super(delegate);
        }

        @Override
        public ByteBuf readBytes(final byte[] destination) {
            this.bulkReads++;
            return super.readBytes(destination);
        }

        @Override
        public ByteBuf readBytes(final byte[] destination, final int index, final int length) {
            this.bulkReads++;
            return super.readBytes(destination, index, length);
        }

        int bulkReads() {
            return this.bulkReads;
        }
    }
}
