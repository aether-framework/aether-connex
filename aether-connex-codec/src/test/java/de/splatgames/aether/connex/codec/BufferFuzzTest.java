package de.splatgames.aether.connex.codec;

import com.code_intelligence.jazzer.junit.FuzzTest;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.ByteBufUtil;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BufferFuzzTest {

    private static final int MAX_STRING_BYTES = 256;

    private static final int MAX_BYTE_ARRAY_LENGTH = 1024;

    private static final int MAX_LIST_ELEMENTS = 64;

    private static final int MAX_MAP_ENTRIES = 32;

    private static final int MAX_ATTRIBUTE_NAME_BYTES = 64;

    private static final Set<DiagnosticCode> DECODE_TIME_CODES = Set.of(
            Diagnostics.VARIABLE_LENGTH_NUMBER_TOO_LONG,
            Diagnostics.VARIABLE_LENGTH_NUMBER_NOT_CANONICAL,
            Diagnostics.VAR_LONG_OUT_OF_RANGE,
            Diagnostics.LENGTH_EXCEEDS_LIMIT,
            Diagnostics.BUFFER_UNDERRUN,
            Diagnostics.STRING_NOT_VALID_UTF_8,
            Diagnostics.UNKNOWN_ENUM_CONSTANT,
            Diagnostics.ELEMENT_COUNT_EXCEEDS_LIMIT,
            Diagnostics.DUPLICATE_MAP_KEY,
            Diagnostics.BOOLEAN_NOT_CANONICAL);

    private static final List<Target> BUFFER_READS = List.of(
            new Target("readBoolean()", PacketBuffer::readBoolean),
            new Target("readByte()", PacketBuffer::readByte),
            new Target("readShort()", PacketBuffer::readShort),
            new Target("readInt()", PacketBuffer::readInt),
            new Target("readLong()", PacketBuffer::readLong),
            new Target("readFloat()", PacketBuffer::readFloat),
            new Target("readDouble()", PacketBuffer::readDouble),
            new Target("readVarInt()", PacketBuffer::readVarInt),
            new Target("readVarIntIfComplete()", PacketBuffer::readVarIntIfComplete),
            new Target("readVarIntZigZag()", PacketBuffer::readVarIntZigZag),
            new Target("readVarLong()", PacketBuffer::readVarLong),
            new Target("readVarLongZigZag()", PacketBuffer::readVarLongZigZag),
            new Target("readString(" + MAX_STRING_BYTES + ")", buffer -> buffer.readString(MAX_STRING_BYTES)),
            new Target("readByteArray(" + MAX_BYTE_ARRAY_LENGTH + ")",
                    buffer -> buffer.readByteArray(MAX_BYTE_ARRAY_LENGTH)),
            new Target("readEnum(Tag.class)", buffer -> buffer.readEnum(Tag.class)));

    private static final Codec<Envelope> ENVELOPE = envelopeCodec();

    private static final Codec<Number> TAGGED_NUMBER = taggedNumberCodec();

    private static final Codec<Map<Spot, String>> SPOTS = spotsCodec();

    private static final List<Target> COMPOSED_DECODES = List.of(
            new Target("a record of a list, a map and an optional", ENVELOPE::decode),
            new Target("a union tagged by an enum ordinal", TAGGED_NUMBER::decode),
            new Target("a map keyed by a record of two numbers", SPOTS::decode));

    @FuzzTest
    void everyBufferReadOfArbitraryBytesReturnsAValueOrRaisesADeclaredViolation(final byte @NotNull [] data) {
        driveEach(BUFFER_READS, data);
    }

    @FuzzTest
    void everyComposedCodecOverArbitraryBytesReturnsAValueOrRaisesADeclaredViolation(final byte @NotNull [] data) {
        driveEach(COMPOSED_DECODES, data);
    }

    @Test
    void aThrowableOutsideTheDeclaredFamilyEscapesTheHarnessRatherThanBeingCaught() {
        final List<Target> netty = List.of(new Target("a read that let its buffer throw", buffer -> {
            throw new IndexOutOfBoundsException("readerIndex(0) + length(4) exceeds writerIndex(0)");
        }));

        assertThatThrownBy(() -> driveEach(netty, new byte[]{0x01, 0x02}))
                .isInstanceOf(IndexOutOfBoundsException.class)
                .hasMessageContaining("exceeds writerIndex");
    }

    @Test
    void anErrorEscapesTheHarnessRatherThanBeingCaught() {
        final List<Target> exhausted = List.of(new Target("a read that ran out of stack", buffer -> {
            throw new StackOverflowError();
        }));

        assertThatThrownBy(() -> driveEach(exhausted, new byte[]{0x01, 0x02}))
                .isInstanceOf(StackOverflowError.class);
    }

    @Test
    void aViolationCarryingACodeNoDecodeOfBytesCanProduceFailsTheHarness() {
        final List<Target> misreported = List.of(new Target("a read reporting a definition code", buffer -> {
            throw new ProtocolViolationException(Diagnostics.COMPOSED_ELEMENT_BUDGET_REFUSED,
                    "A composition budget was refused, which is not something a peer can cause.");
        }));

        assertThatThrownBy(() -> driveEach(misreported, new byte[]{0x01, 0x02}))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("AC2009")
                .hasMessageContaining("no decode of arbitrary bytes may produce");
    }

    @Test
    void aReadThatReturnsNothingFailsTheHarness() {
        final List<Target> empty = List.of(new Target("a read that returned null", buffer -> null));

        assertThatThrownBy(() -> driveEach(empty, new byte[]{0x01, 0x02}))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("returned null");
    }

    /**
     * A map whose keys are records rather than strings is told apart by the encodings of its keys, so
     * what it decodes must write back as exactly the bytes it was read from: one key fewer, or two
     * keys of one encoding, would show as a shorter or a different run of bytes.
     *
     * @param data the bytes to read
     */
    @FuzzTest(maxDuration = "30s")
    void aMapKeyedByARecordWritesBackTheBytesItWasReadFrom(final byte @NotNull [] data) {
        final ByteBuf bytes = Unpooled.wrappedBuffer(data);
        final ByteBuf written = Unpooled.buffer();
        try {
            final Map<Spot, String> spots;
            try {
                spots = SPOTS.decode(PacketBuffer.wrapping(bytes));
            } catch (final ProtocolViolationException violation) {
                if (!DECODE_TIME_CODES.contains(violation.code())) {
                    throw new AssertionError("a map keyed by a record raised " + violation.code()
                            + ", which no decode of arbitrary bytes may produce, for " + hex(data), violation);
                }
                return;
            }
            SPOTS.encode(PacketBuffer.wrapping(written), spots);
            final int read = data.length - bytes.readableBytes();
            if (!Unpooled.wrappedBuffer(data, 0, read).equals(written)) {
                throw new AssertionError("a map keyed by a record decoded from " + hex(data)
                        + " wrote back " + hex(ByteBufUtil.getBytes(written)));
            }
        } finally {
            written.release();
            bytes.release();
        }
    }

    private static void driveEach(final @NotNull List<Target> targets, final byte @NotNull [] data) {
        for (final Target target : targets) {
            final ByteBuf bytes = Unpooled.wrappedBuffer(data);
            try {
                final Object value = target.read().apply(PacketBuffer.wrapping(bytes));
                if (value == null) {
                    throw new AssertionError(target.name() + " returned null for " + hex(data));
                }
            } catch (final ProtocolViolationException violation) {
                if (!DECODE_TIME_CODES.contains(violation.code())) {
                    throw new AssertionError(target.name() + " raised " + violation.code()
                            + ", which no decode of arbitrary bytes may produce, for " + hex(data), violation);
                }
            } finally {
                bytes.release();
            }
        }
    }

    @NotNull
    private static String hex(final byte @NotNull [] data) {
        return "[" + HexFormat.ofDelimiter(" ").formatHex(data) + "]";
    }

    @NotNull
    private static Codec<Envelope> envelopeCodec() {
        final Codec<List<Integer>> ids =
                CodecCombinators.list(CodecCombinators.declaring(Codecs.VAR_INT, 1), MAX_LIST_ELEMENTS);
        final Codec<Map<String, Integer>> attributes = CodecCombinators.map(
                CodecCombinators.declaring(Codecs.string(MAX_ATTRIBUTE_NAME_BYTES), 1),
                CodecCombinators.declaring(Codecs.VAR_INT, 1),
                MAX_MAP_ENTRIES);
        final Codec<Optional<String>> label =
                CodecCombinators.optional(CodecCombinators.declaring(Codecs.string(MAX_STRING_BYTES), 1));

        return CodecCombinators.record3(ids, Envelope::ids, attributes, Envelope::attributes, label,
                Envelope::label, Envelope::new);
    }

    @NotNull
    private static Codec<Map<Spot, String>> spotsCodec() {
        final Codec<Integer> number = CodecCombinators.declaring(Codecs.VAR_INT, 1);
        return CodecCombinators.map(
                CodecCombinators.record2(number, Spot::column, number, Spot::row, Spot::new),
                CodecCombinators.declaring(Codecs.string(MAX_ATTRIBUTE_NAME_BYTES), 1),
                MAX_MAP_ENTRIES);
    }

    @NotNull
    private static Codec<Number> taggedNumberCodec() {
        final Map<NumberKind, CodecCombinators.UnionCase<? extends Number>> cases = Map.of(
                NumberKind.WHOLE,
                new CodecCombinators.UnionCase<>(Integer.class, CodecCombinators.declaring(Codecs.VAR_INT, 1)),
                NumberKind.WIDE,
                new CodecCombinators.UnionCase<>(Long.class, CodecCombinators.declaring(Codecs.VAR_LONG, 1)));

        return CodecCombinators.union(NumberKind.class,
                value -> value instanceof Integer ? NumberKind.WHOLE : NumberKind.WIDE, cases);
    }

    private record Target(@NotNull String name, @NotNull Function<PacketBuffer, Object> read) {
    }

    private record Envelope(@NotNull List<Integer> ids,
                            @NotNull Map<String, Integer> attributes,
                            @NotNull Optional<String> label) {
    }

    /**
     * A key that is not {@link Comparable}, with the hash code a record of two numbers gets.
     */
    private record Spot(int column, int row) {
    }

    private enum Tag {
        ALPHA,
        BETA,
        GAMMA
    }

    private enum NumberKind {
        WHOLE,
        WIDE
    }
}
