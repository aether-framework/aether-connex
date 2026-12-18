package de.splatgames.aether.connex.api.buffer;

import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.properties.Falsification;
import de.splatgames.aether.connex.api.properties.Generator;
import de.splatgames.aether.connex.api.properties.Generators;
import de.splatgames.aether.connex.api.properties.PropertyRunner;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Round trip and canonicity, over every value the buffer can carry rather than over the three
 * somebody thought of.
 *
 * <p>Canonicity is seeded from bytes rather than from values, which is the only form of it with any
 * strength: seeded from a value, every byte sequence the reader is handed came out of this class's
 * own writer, so a read that accepts two spellings of one value passes untouched. That is not a
 * hypothetical - it is how {@link PacketBuffer#readBoolean()} came to accept 255 spellings of
 * {@code true} through four units and two reviews. The comparison is against the bytes the decode
 * consumed rather than against the whole seed, because a mutated length prefix legitimately makes a
 * shorter value out of a longer seed.
 *
 * <p>Split invariance and progress are not here and cannot be: this class reads a buffer that is
 * already whole, so there is no "ask for more" outcome at this layer to have a property about.
 *
 * <p><b>This file holds property-based tests and nothing else.</b> An example-based test - one fixed
 * input, one assertion, no generator - belongs in {@code PacketBufferTest}, even when it exists only
 * to guard a defect a property in this file found, so that a reader looking for the example-based
 * tests has exactly one place to look.
 */
class PacketBufferPropertiesTest {

    private static final int VAR_INT_MAX_VALUE = 2_097_151;

    private static final int ZIG_ZAG_VAR_INT_MAX_VALUE = 1_048_575;

    private static final int ZIG_ZAG_VAR_INT_MIN_VALUE = -1_048_576;

    /**
     * No surrogate: an unpaired one is a broken string rather than a wire condition, and the writer
     * refuses it by design. Written as escapes because this repository's sources are ASCII.
     */
    private static final String WELL_FORMED_CHARACTERS =
            "abcXYZ019 -_" + charactersBetween('\u00a1', '\u07ff') + charactersBetween('\u4e00', '\u9fff');

    private static final Generator<Integer> VAR_INT_VALUES = Generators.integers(0, VAR_INT_MAX_VALUE);

    private static final Generator<Integer> ZIG_ZAG_VAR_INT_VALUES =
            Generators.integers(ZIG_ZAG_VAR_INT_MIN_VALUE, ZIG_ZAG_VAR_INT_MAX_VALUE);

    private static final Generator<Long> VAR_LONG_VALUES = Generators.longs(Long.MIN_VALUE, Long.MAX_VALUE);

    private static final Generator<String> STRING_VALUES = Generators.strings(WELL_FORMED_CHARACTERS, 64);

    private static final Generator<byte[]> BYTE_ARRAY_VALUES = Generators.byteArrays(128);

    /**
     * The {@code NaN} bit patterns, drawn on their own because four uniform bytes are one about four
     * times in a thousand. {@link Float#intBitsToFloat} may not preserve a payload, and a payload that
     * failed to survive is a value with two encodings - exactly what this property exists to catch.
     */
    private static final Generator<Integer> NAN_FLOAT_BITS = Generators.integers(0x7f80_0001, 0x7fff_ffff);

    private static final Generator<Long> NAN_DOUBLE_BITS =
            Generators.longs(0x7ff0_0000_0000_0001L, 0x7fff_ffff_ffff_ffffL);

    /**
     * Borrowed for its shrinker alone: a counterexample to canonicity is a byte sequence, and the
     * simpler sequence that still breaks it is the one worth reporting.
     */
    private static final Generator<byte[]> ARBITRARY_BYTES = Generators.byteArrays(1);

    /**
     * Every read on this class paired with the write that is supposed to undo it, and with a source of
     * valid encodings for the pair. A fixed-width read needs no encoder beyond random bytes of its own
     * width, because every byte string of that width already is an encoding.
     *
     * <p>{@link PacketBuffer#readVarIntIfComplete()} is not one of these shapes, and it never can be:
     * canonicity compares the bytes a decode consumed against the bytes re-encoding its answer
     * produces, and an incomplete answer consumes no bytes and has no value to re-encode. Three
     * distinct byte sequences (empty, {@code {0x80}}, {@code {0x80,0x80}}) all answer
     * {@link PacketBuffer#VAR_INT_INCOMPLETE}, and {@link PacketBuffer#writeVarInt(int)} refuses that
     * sentinel outright - there is no write to pair it with, so it belongs to
     * {@link PacketBufferSurfaceTest} and {@code BufferFuzzTest} rather than to this list.
     */
    private static final List<Shape> EVERY_SHAPE = List.of(
            new Shape("boolean", random -> new byte[]{(byte) (random.nextBoolean() ? 1 : 0)},
                    (in, out) -> out.writeBoolean(in.readBoolean())),
            new Shape("byte", random -> randomBytes(random, Byte.BYTES),
                    (in, out) -> out.writeByte(in.readByte())),
            new Shape("short", random -> randomBytes(random, Short.BYTES),
                    (in, out) -> out.writeShort(in.readShort())),
            new Shape("int", random -> randomBytes(random, Integer.BYTES),
                    (in, out) -> out.writeInt(in.readInt())),
            new Shape("long", random -> randomBytes(random, Long.BYTES),
                    (in, out) -> out.writeLong(in.readLong())),
            new Shape("float", random -> randomBytes(random, Float.BYTES),
                    (in, out) -> out.writeFloat(in.readFloat())),
            new Shape("double", random -> randomBytes(random, Double.BYTES),
                    (in, out) -> out.writeDouble(in.readDouble())),
            new Shape("float over NaN payloads", random -> encodedInt(NAN_FLOAT_BITS.generate(random)),
                    (in, out) -> out.writeFloat(in.readFloat())),
            new Shape("double over NaN payloads", random -> encodedLong(NAN_DOUBLE_BITS.generate(random)),
                    (in, out) -> out.writeDouble(in.readDouble())),
            new Shape("VarInt", random -> encodedVarInt(VAR_INT_VALUES.generate(random)),
                    (in, out) -> out.writeVarInt(in.readVarInt())),
            new Shape("zig-zag VarInt", random -> encodedZigZagVarInt(ZIG_ZAG_VAR_INT_VALUES.generate(random)),
                    (in, out) -> out.writeVarIntZigZag(in.readVarIntZigZag())),
            new Shape("VarLong", random -> encodedVarLong(VAR_LONG_VALUES.generate(random)),
                    (in, out) -> out.writeVarLong(in.readVarLong())),
            new Shape("zig-zag VarLong", random -> encodedZigZagVarLong(VAR_LONG_VALUES.generate(random)),
                    (in, out) -> out.writeVarLongZigZag(in.readVarLongZigZag())),
            new Shape("string", random -> encodedString(STRING_VALUES.generate(random)),
                    (in, out) -> out.writeString(in.readString(1024))),
            new Shape("byte array", random -> encodedByteArray(BYTE_ARRAY_VALUES.generate(random)),
                    (in, out) -> out.writeByteArray(in.readByteArray(1024))),
            new Shape("enum", random -> encodedVarInt(random.nextInt(PacketDirection.values().length)),
                    (in, out) -> out.writeEnum(in.readEnum(PacketDirection.class))));

    // --- Round trip -----------------------------------------------------------------------------

    @Test
    void aPlainVarIntSurvivesTheRoundTrip() {
        PropertyRunner.check(VAR_INT_VALUES, value -> {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                PacketBuffer.wrapping(bytes).writeVarInt(value);
                assertThat(PacketBuffer.wrapping(bytes).readVarInt()).isEqualTo(value);
            } finally {
                bytes.release();
            }
        });
    }

    @Test
    void aZigZagVarIntSurvivesTheRoundTrip() {
        PropertyRunner.check(ZIG_ZAG_VAR_INT_VALUES, value -> {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                PacketBuffer.wrapping(bytes).writeVarIntZigZag(value);
                assertThat(PacketBuffer.wrapping(bytes).readVarIntZigZag()).isEqualTo(value);
            } finally {
                bytes.release();
            }
        });
    }

    @Test
    void aPlainVarLongSurvivesTheRoundTripAcrossTheWholeRangeOfLong() {
        PropertyRunner.check(VAR_LONG_VALUES, value -> {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                PacketBuffer.wrapping(bytes).writeVarLong(value);
                assertThat(PacketBuffer.wrapping(bytes).readVarLong()).isEqualTo(value);
            } finally {
                bytes.release();
            }
        });
    }

    @Test
    void aZigZagVarLongSurvivesTheRoundTripAcrossTheWholeRangeOfLong() {
        PropertyRunner.check(VAR_LONG_VALUES, value -> {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                PacketBuffer.wrapping(bytes).writeVarLongZigZag(value);
                assertThat(PacketBuffer.wrapping(bytes).readVarLongZigZag()).isEqualTo(value);
            } finally {
                bytes.release();
            }
        });
    }

    @Test
    void aStringSurvivesTheRoundTrip() {
        PropertyRunner.check(STRING_VALUES, value -> {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                PacketBuffer.wrapping(bytes).writeString(value);
                assertThat(PacketBuffer.wrapping(bytes).readString(1024)).isEqualTo(value);
            } finally {
                bytes.release();
            }
        });
    }

    @Test
    void aByteArraySurvivesTheRoundTrip() {
        PropertyRunner.check(BYTE_ARRAY_VALUES, value -> {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                PacketBuffer.wrapping(bytes).writeByteArray(value);
                assertThat(PacketBuffer.wrapping(bytes).readByteArray(1024)).isEqualTo(value);
            } finally {
                bytes.release();
            }
        });
    }

    // --- Canonicity, seeded from bytes rather than from a value -----------------------------------

    @Test
    void everyReadWritesBackExactlyTheBytesItDecodedFrom() {
        for (final Shape shape : EVERY_SHAPE) {
            canonicityHolds(shape);
        }
    }

    @Test
    void everyShapesPerturbedSeedsReachADecodeAtARateWorthReporting() {
        final Map<String, Double> perturbedDecodedRate = new LinkedHashMap<>();
        for (final Shape shape : EVERY_SHAPE) {
            perturbedDecodedRate.put(shape.name(), perturbedDecodedFractionOf(shape));
        }

        System.out.println("Perturbed-seed decode rate per shape: " + perturbedDecodedRate);
        assertThat(perturbedDecodedRate)
                .as("every shape reports a rate, and every rate is a fraction")
                .hasSameSizeAs(EVERY_SHAPE)
                .allSatisfy((name, fraction) -> assertThat(fraction).as(name).isBetween(0.0, 1.0));
    }

    @Test
    void theByteSeededPropertyReachesAC2001ForEveryShapeCarryingAVariableLengthGroup() {
        final Set<String> shapesWithAVariableLengthGroup = Set.of(
                "VarInt", "zig-zag VarInt", "VarLong", "zig-zag VarLong", "string", "byte array", "enum");
        for (final Shape shape : EVERY_SHAPE) {
            if (!shapesWithAVariableLengthGroup.contains(shape.name())) {
                continue;
            }
            assertThat(countAC2001Occurrences(shape, 20_000))
                    .as("%s: AC2001 is reachable from the byte-seeded property", shape.name())
                    .isGreaterThan(0);
        }
    }

    @Test
    void aVarIntPaddedWithAZeroPayloadByteIsRejectedThoughItDecodesToTheSameValue() {
        PropertyRunner.check(Generators.integers(0, 16_383), value -> {
            final ByteBuf bytes =
                    Unpooled.wrappedBuffer(paddedWithOneZeroPayloadByte(encodedVarInt(value)));
            try {
                final Throwable rejected = catchThrowable(() -> PacketBuffer.wrapping(bytes).readVarInt());

                assertThat(rejected)
                        .isInstanceOf(ProtocolViolationException.class)
                        .hasMessageContaining("AC2001");
            } finally {
                bytes.release();
            }
        });
    }

    @Test
    void aVarLongPaddedWithAZeroPayloadByteIsRejectedThoughItDecodesToTheSameValue() {
        PropertyRunner.check(Generators.longs(0L, (1L << 56) - 1), value -> {
            final ByteBuf bytes =
                    Unpooled.wrappedBuffer(paddedWithOneZeroPayloadByte(encodedVarLong(value)));
            try {
                final Throwable rejected =
                        catchThrowable(() -> PacketBuffer.wrapping(bytes).readVarLong());

                assertThat(rejected)
                        .isInstanceOf(ProtocolViolationException.class)
                        .hasMessageContaining("AC2001");
            } finally {
                bytes.release();
            }
        });
    }

    // --- Nothing but a violation escapes ---------------------------------------------------------

    @Test
    void arbitraryBytesAreEitherDecodedOrRejectedAsAViolationAndNeverAnythingElse() {
        PropertyRunner.check(Generators.byteArrays(16), frame -> {
            assertThat(outcomeOf(frame, buffer -> buffer.readBoolean())).isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readVarInt())).isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readVarIntIfComplete()))
                    .as("never a violation this call cannot throw, and never anything but the two "
                            + "outcomes readVarInt itself is allowed - it just never lets AC2004 escape")
                    .isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readVarLong())).isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readVarIntZigZag())).isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readVarLongZigZag()))
                    .isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readString(64))).isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readByteArray(64))).isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readEnum(PacketDirection.class)))
                    .isIn("decoded", "rejected");
            assertThat(outcomeOf(frame, buffer -> buffer.readInt())).isIn("decoded", "rejected");
        });
    }

    // --- The property and the measurement, written once each --------------------------------------

    /**
     * A seed the read refuses is skipped rather than failed: canonicity is a claim about byte
     * sequences that are encodings. Only the read can raise a violation here - none of the writes on
     * this class does - so catching it around the pair cannot mask a broken write.
     */
    private static void canonicityHolds(final @NotNull Shape shape) {
        PropertyRunner.check(new Seeds(shape.encoding()), seed -> {
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            final ByteBuf writtenBack = Unpooled.buffer();
            try {
                try {
                    shape.transcode().through(PacketBuffer.wrapping(source), PacketBuffer.wrapping(writtenBack));
                } catch (final ProtocolViolationException notAnEncoding) {
                    return;
                }

                assertThat(toArray(writtenBack))
                        .as("%s canonicity, seeded from %s", shape.name(), Arrays.toString(seed.bytes()))
                        .isEqualTo(Arrays.copyOf(seed.bytes(), source.readerIndex()));
            } finally {
                source.release();
                writtenBack.release();
            }
        });
    }

    /**
     * The unperturbed half is excluded on purpose: it always decodes for a well-behaved writer, so
     * folding it in would report a rate about the generator rather than about the reader.
     */
    private static double perturbedDecodedFractionOf(final @NotNull Shape shape) {
        final int[] counts = {0, 0};
        final Optional<Falsification<Seed>> outcome = PropertyRunner.falsify(new Seeds(shape.encoding()), seed -> {
            if (!seed.perturbed()) {
                return;
            }
            counts[0]++;
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            final ByteBuf writtenBack = Unpooled.buffer();
            try {
                shape.transcode().through(PacketBuffer.wrapping(source), PacketBuffer.wrapping(writtenBack));
                counts[1]++;
            } catch (final ProtocolViolationException rejected) {
                // Counted by omission: this seed is not an encoding of anything.
            } finally {
                source.release();
                writtenBack.release();
            }
        }, PropertyRunner.DEFAULT_SEED, PropertyRunner.DEFAULT_TRIALS);

        assertThat(outcome).as("the measuring property cannot fail").isEmpty();
        return counts[0] == 0 ? 0.0 : (double) counts[1] / counts[0];
    }

    private static int countAC2001Occurrences(final @NotNull Shape shape, final int trials) {
        final int[] count = {0};
        final Optional<Falsification<Seed>> outcome = PropertyRunner.falsify(new Seeds(shape.encoding()), seed -> {
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            final ByteBuf writtenBack = Unpooled.buffer();
            try {
                shape.transcode().through(PacketBuffer.wrapping(source), PacketBuffer.wrapping(writtenBack));
            } catch (final ProtocolViolationException violation) {
                if (violation.getMessage() != null && violation.getMessage().contains("AC2001")) {
                    count[0]++;
                }
            } finally {
                source.release();
                writtenBack.release();
            }
        }, PropertyRunner.DEFAULT_SEED, trials);

        assertThat(outcome).as("the measuring property cannot fail").isEmpty();
        return count[0];
    }

    // --- Helpers -----------------------------------------------------------------------------------

    private static String charactersBetween(final char first, final char last) {
        final StringBuilder characters = new StringBuilder(last - first + 1);
        for (char character = first; character <= last; character++) {
            characters.append(character);
        }
        return characters.toString();
    }

    private static String outcomeOf(final byte[] frame, final Read read) {
        final ByteBuf bytes = Unpooled.wrappedBuffer(frame.clone());
        try {
            final Throwable thrown = catchThrowable(() -> read.from(PacketBuffer.wrapping(bytes)));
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

    private static byte[] randomBytes(final RandomGenerator random, final int length) {
        final byte[] bytes = new byte[length];
        random.nextBytes(bytes);
        return bytes;
    }

    private static byte[] encodedInt(final int value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeInt(value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] encodedLong(final long value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeLong(value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] encodedVarInt(final int value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarInt(value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] encodedVarLong(final long value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarLong(value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] encodedZigZagVarInt(final int value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarIntZigZag(value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] encodedZigZagVarLong(final long value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeVarLongZigZag(value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] encodedString(final String value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeString(value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] encodedByteArray(final byte[] value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            PacketBuffer.wrapping(bytes).writeByteArray(value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    private static byte[] paddedWithOneZeroPayloadByte(final byte[] minimal) {
        final byte[] padded = Arrays.copyOf(minimal, minimal.length + 1);
        padded[minimal.length - 1] |= (byte) 0x80;
        padded[minimal.length] = 0x00;
        return padded;
    }

    private static byte[] toArray(final ByteBuf buffer) {
        final byte[] copy = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), copy);
        return copy;
    }

    @FunctionalInterface
    private interface Read {

        void from(PacketBuffer buffer);
    }

    @FunctionalInterface
    private interface Encoding {

        byte[] draw(@NotNull RandomGenerator random);
    }

    /**
     * A read and the write that undoes it, applied in one step so that the value between them needs no
     * type the table would have to be generic over.
     */
    @FunctionalInterface
    private interface Transcode {

        void through(@NotNull PacketBuffer source, @NotNull PacketBuffer sink);
    }

    private record Shape(@NotNull String name, @NotNull Encoding encoding, @NotNull Transcode transcode) {
    }

    /**
     * The {@code perturbed} flag is what lets {@link #perturbedDecodedFractionOf(Shape)} measure only
     * the half of the seeds that can say anything about the reader.
     */
    private record Seed(byte @NotNull [] bytes, boolean perturbed) {
    }

    /**
     * A valid encoding, half the time mutated by one of four moves: one byte replaced, one inserted,
     * one deleted, or the leading variable-length group re-spelled one or two continuation bytes
     * longer.
     *
     * <p>Half rather than all, because both halves are needed. The unperturbed half is what keeps the
     * property reaching a decode at all for a shape like a boolean, where 254 of 256 bytes are not an
     * encoding; the perturbed half is the only one that can present the reader with bytes its own
     * writer would never emit.
     *
     * <p>Replacement alone would not do, and that gap is what this construction was rewritten to
     * close: it never changes a seed's length, so it can never turn a one-byte minimal {@code VarInt}
     * - every list count, map count, union tag, presence byte and enum ordinal this project writes -
     * into the longer, non-minimal spelling {@code AC2001} exists to catch.
     */
    private record Seeds(@NotNull Encoding encoding) implements Generator<Seed> {

        @Override
        public @NotNull Seed generate(final @NotNull RandomGenerator random) {
            final byte[] valid = this.encoding.draw(random);
            if (random.nextBoolean()) {
                return new Seed(valid, false);
            }
            return new Seed(mutate(valid, random), true);
        }

        @Override
        public @NotNull List<Seed> shrink(final @NotNull Seed value) {
            return ARBITRARY_BYTES.shrink(value.bytes()).stream()
                    .map(bytes -> new Seed(bytes, value.perturbed()))
                    .toList();
        }
    }

    private static byte[] mutate(final byte[] valid, final RandomGenerator random) {
        if (valid.length == 0) {
            return valid;
        }
        return switch (random.nextInt(4)) {
            case 0 -> replaceOneByte(valid, random);
            case 1 -> insertOneByte(valid, random);
            case 2 -> deleteOneByte(valid, random);
            default -> padLeadingVariableLengthGroup(valid, 1 + random.nextInt(2));
        };
    }

    private static byte[] replaceOneByte(final byte[] valid, final RandomGenerator random) {
        final byte[] result = valid.clone();
        result[random.nextInt(result.length)] = (byte) random.nextInt(1 << Byte.SIZE);
        return result;
    }

    private static byte[] insertOneByte(final byte[] valid, final RandomGenerator random) {
        final int index = random.nextInt(valid.length + 1);
        final byte[] result = new byte[valid.length + 1];
        System.arraycopy(valid, 0, result, 0, index);
        result[index] = (byte) random.nextInt(1 << Byte.SIZE);
        System.arraycopy(valid, index, result, index + 1, valid.length - index);
        return result;
    }

    private static byte[] deleteOneByte(final byte[] valid, final RandomGenerator random) {
        if (valid.length == 1) {
            return new byte[0];
        }
        final int index = random.nextInt(valid.length);
        final byte[] result = new byte[valid.length - 1];
        System.arraycopy(valid, 0, result, 0, index);
        System.arraycopy(valid, index + 1, result, index, valid.length - index - 1);
        return result;
    }

    /**
     * The group's terminator is the first byte, scanning from the front, whose continuation bit
     * ({@code 0x80}) is clear; setting that bit and inserting a {@code 0x00} after it grows the group
     * by one byte and leaves every following byte exactly where it was relative to the new terminator.
     * Applied once to the one-byte encoding of {@code 0} this gives {@code [0x80, 0x00]}, and applied
     * twice to that of {@code 15}, {@code [0x8F, 0x80, 0x00]}. An encoding with no such byte - every
     * byte carries the continuation bit, as a fixed-width read's random bytes may - has nothing to pad
     * and is returned unchanged rather than corrupted.
     */
    private static byte[] padLeadingVariableLengthGroup(final byte[] valid, final int times) {
        byte[] result = valid.clone();
        for (int step = 0; step < times; step++) {
            int terminator = 0;
            while (terminator < result.length && (result[terminator] & 0x80) != 0) {
                terminator++;
            }
            if (terminator >= result.length) {
                break;
            }
            final byte[] padded = new byte[result.length + 1];
            System.arraycopy(result, 0, padded, 0, terminator);
            padded[terminator] = (byte) (result[terminator] | 0x80);
            padded[terminator + 1] = 0x00;
            System.arraycopy(result, terminator + 1, padded, terminator + 2, result.length - terminator - 1);
            result = padded;
        }
        return result;
    }
}
