package de.splatgames.aether.connex.codec;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.buffer.PacketBuffer;
import de.splatgames.aether.connex.api.diagnostic.ProtocolViolationException;
import de.splatgames.aether.connex.api.properties.Falsification;
import de.splatgames.aether.connex.api.properties.Generator;
import de.splatgames.aether.connex.api.properties.Generators;
import de.splatgames.aether.connex.api.properties.PropertyRunner;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.CompositeByteBuf;
import io.netty.buffer.Unpooled;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Round trip, canonicity and split invariance, over every codec in {@link Codecs} and over one codec
 * composed out of two of them.
 *
 * <p>Canonicity is seeded from bytes rather than from values, which is the only form of it with any
 * strength: seeded from a value, every byte sequence the decoder is handed came out of the matching
 * encoder, so a read that accepts two spellings of one value passes untouched. Progress is not among
 * the properties and cannot be at this layer - a codec is handed a frame that has already arrived in
 * full, so "asks for more" has nothing to refer to.
 *
 * <p>A codec added to this module belongs in {@link #EVERY_CODEC}, which is what all three properties
 * iterate.
 */
class CodecsPropertiesTest {

    private static final int VAR_INT_MAX_VALUE = 2_097_151;

    private static final int ZIG_ZAG_VAR_INT_MAX_VALUE = 1_048_575;

    private static final int ZIG_ZAG_VAR_INT_MIN_VALUE = -1_048_576;

    /**
     * Borrowed for its shrinker alone: a counterexample to canonicity is a byte sequence, and the
     * simpler sequence that still breaks it is the one worth reporting.
     */
    private static final Generator<byte[]> ARBITRARY_BYTES = Generators.byteArrays(1);

    /**
     * The {@code NaN} bit patterns, drawn on their own because a generator over the whole of
     * {@code int} reaches one about four times in a thousand and the sign bit about once in five
     * hundred. {@link Float#intBitsToFloat} may not preserve a payload, and a payload that failed to
     * survive is a value with two encodings - exactly what canonicity exists to catch.
     */
    private static final Generator<Integer> NAN_FLOAT_BITS = Generators.integers(0x7f80_0001, 0x7fff_ffff);

    private static final Generator<Integer> NAN_FLOAT_BITS_NEGATIVE = Generators.integers(0xff80_0001, 0xffff_ffff);

    private static final Generator<Long> NAN_DOUBLE_BITS =
            Generators.longs(0x7ff0_0000_0000_0001L, 0x7fff_ffff_ffff_ffffL);

    private static final Generator<Long> NAN_DOUBLE_BITS_NEGATIVE =
            Generators.longs(0xfff0_0000_0000_0001L, 0xffff_ffff_ffff_ffffL);

    /**
     * No surrogate: an unpaired one is a broken string rather than a wire condition, and the writer
     * refuses it by design. Written as escapes because this repository's sources are ASCII.
     */
    private static final String WELL_FORMED_CHARACTERS =
            "abcXYZ019 -_" + charactersBetween('\u00a1', '\u017f') + charactersBetween('\u4e00', '\u4eff');

    private static final List<CodecCase<?>> EVERY_CODEC = List.<CodecCase<?>>of(
            new CodecCase<>("BOOLEAN", BooleanGenerator.INSTANCE, Codecs.BOOLEAN),
            new CodecCase<>("BYTE", new ByteGenerator(Generators.integers(Byte.MIN_VALUE, Byte.MAX_VALUE)),
                    Codecs.BYTE),
            new CodecCase<>("SHORT", new ShortGenerator(Generators.integers(Short.MIN_VALUE, Short.MAX_VALUE)),
                    Codecs.SHORT),
            new CodecCase<>("INT", Generators.integers(Integer.MIN_VALUE, Integer.MAX_VALUE), Codecs.INT),
            new CodecCase<>("LONG", Generators.longs(Long.MIN_VALUE, Long.MAX_VALUE), Codecs.LONG),
            new CodecCase<>("FLOAT", new FloatGenerator(Generators.integers(Integer.MIN_VALUE, Integer.MAX_VALUE)),
                    Codecs.FLOAT),
            new CodecCase<>("DOUBLE", new DoubleGenerator(Generators.longs(Long.MIN_VALUE, Long.MAX_VALUE)),
                    Codecs.DOUBLE),
            new CodecCase<>("FLOAT over positive NaN payloads", new FloatGenerator(NAN_FLOAT_BITS), Codecs.FLOAT),
            new CodecCase<>("FLOAT over negative NaN payloads", new FloatGenerator(NAN_FLOAT_BITS_NEGATIVE),
                    Codecs.FLOAT),
            new CodecCase<>("DOUBLE over positive NaN payloads", new DoubleGenerator(NAN_DOUBLE_BITS), Codecs.DOUBLE),
            new CodecCase<>("DOUBLE over negative NaN payloads", new DoubleGenerator(NAN_DOUBLE_BITS_NEGATIVE),
                    Codecs.DOUBLE),
            new CodecCase<>("VAR_INT", Generators.integers(0, VAR_INT_MAX_VALUE), Codecs.VAR_INT),
            new CodecCase<>("VAR_INT_ZIG_ZAG",
                    Generators.integers(ZIG_ZAG_VAR_INT_MIN_VALUE, ZIG_ZAG_VAR_INT_MAX_VALUE),
                    Codecs.VAR_INT_ZIG_ZAG),
            new CodecCase<>("VAR_LONG", Generators.longs(Long.MIN_VALUE, Long.MAX_VALUE), Codecs.VAR_LONG),
            new CodecCase<>("VAR_LONG_ZIG_ZAG", Generators.longs(Long.MIN_VALUE, Long.MAX_VALUE),
                    Codecs.VAR_LONG_ZIG_ZAG),
            new CodecCase<>("string(1024)", Generators.strings(WELL_FORMED_CHARACTERS, 32), Codecs.string(1024)),
            new CodecCase<>("byteArray(1024)", Generators.byteArrays(128), Codecs.byteArray(1024)),
            new CodecCase<>("enumConstant(TrafficLight.class)", new EnumGenerator<>(TrafficLight.values()),
                    Codecs.enumConstant(TrafficLight.class)),
            new CodecCase<>("a codec composed from string(96) and VAR_INT",
                    new GreetingGenerator(Generators.strings(WELL_FORMED_CHARACTERS, 32),
                            Generators.integers(0, VAR_INT_MAX_VALUE)),
                    new GreetingCodec()));

    // --- The three properties -----------------------------------------------------------------------

    @Test
    void everyCodecDecodesAnEncodedValueBackToTheOriginalAndConsumesExactlyItsBytes() {
        for (final CodecCase<?> subject : EVERY_CODEC) {
            roundTripHolds(subject);
        }
    }

    @Test
    void everyCodecReEncodesADecodedValueIntoExactlyTheBytesItWasDecodedFrom() {
        for (final CodecCase<?> subject : EVERY_CODEC) {
            canonicityHolds(subject);
        }
    }

    @Test
    void everyCodecsPerturbedSeedsReachADecodeAtARateWorthReporting() {
        final Map<String, Double> perturbedDecodedRate = new LinkedHashMap<>();
        for (final CodecCase<?> subject : EVERY_CODEC) {
            perturbedDecodedRate.put(subject.name(), perturbedDecodedFractionOf(subject));
        }

        System.out.println("Perturbed-seed decode rate per codec: " + perturbedDecodedRate);
        assertThat(perturbedDecodedRate)
                .as("every codec reports a rate, and every rate is a fraction")
                .hasSameSizeAs(EVERY_CODEC)
                .allSatisfy((name, fraction) -> assertThat(fraction).as(name).isBetween(0.0, 1.0));
    }

    @Test
    void theByteSeededPropertyReachesAC2001ForEveryCodecCarryingAVariableLengthGroup() {
        final Set<String> codecsWithAVariableLengthGroup = Set.of(
                "VAR_INT", "VAR_INT_ZIG_ZAG", "VAR_LONG", "VAR_LONG_ZIG_ZAG", "string(1024)",
                "byteArray(1024)", "enumConstant(TrafficLight.class)",
                "a codec composed from string(96) and VAR_INT");
        for (final CodecCase<?> subject : EVERY_CODEC) {
            if (!codecsWithAVariableLengthGroup.contains(subject.name())) {
                continue;
            }
            assertThat(countAC2001Occurrences(subject, 20_000))
                    .as("%s: AC2001 is reachable from the byte-seeded property", subject.name())
                    .isGreaterThan(0);
        }
    }

    @Test
    void everyCodecDecodesTheSameValueFromOneFragmentPerByteAsFromOneContiguousRun() {
        for (final CodecCase<?> subject : EVERY_CODEC) {
            splitInvarianceHolds(subject);
        }
    }

    @Test
    void everyCodecAnswersArbitraryBytesWithAValueOrAViolationAndNothingElse() {
        PropertyRunner.check(Generators.byteArrays(16), frame -> {
            for (final CodecCase<?> subject : EVERY_CODEC) {
                assertThat(outcomeOf(subject.codec(), frame))
                        .as("%s given %d arbitrary bytes", subject.name(), frame.length)
                        .isIn("decoded", "rejected");
            }
        });
    }

    // --- A known encoding, because every property above only ever compares a codec against itself ----

    @Test
    void theComposedCodecWritesTheNameBeforeTheRepeatInTheKnownByteLayout() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            new GreetingCodec().encode(PacketBuffer.wrapping(bytes), new Greeting("hi", 5));

            // VarInt length 2, then 'h' (0x68), 'i' (0x69), then the repeat field as a one-byte VarInt.
            assertThat(toArray(bytes)).containsExactly(0x02, 0x68, 0x69, 0x05);
        } finally {
            bytes.release();
        }
    }

    @Test
    void aComposedEncodeThatFailsOnItsSecondFieldLeavesTheFirstFieldsBytesInTheBuffer() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final GreetingCodec codec = new GreetingCodec();

            assertThatThrownBy(() -> codec.encode(PacketBuffer.wrapping(bytes), new Greeting("hi", -1)))
                    .isInstanceOf(IllegalArgumentException.class);

            assertThat(toArray(bytes))
                    .as("the name field, which encoded before the repeat field failed, stays in the buffer")
                    .containsExactly(0x02, 0x68, 0x69);
        } finally {
            bytes.release();
        }
    }

    // --- The properties, written once each ------------------------------------------------------------

    private static <T> void roundTripHolds(final CodecCase<T> subject) {
        PropertyRunner.check(subject.generator(), value -> {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                subject.codec().encode(PacketBuffer.wrapping(bytes), value);
                final int written = bytes.readableBytes();
                final T decoded = subject.codec().decode(PacketBuffer.wrapping(bytes));

                assertRoundTripEqual(subject.name(), decoded, value);
                assertThat(written - bytes.readableBytes())
                        .as("%s consumed all of the %d bytes it wrote", subject.name(), written)
                        .isEqualTo(written);
            } finally {
                bytes.release();
            }
        });
    }

    /**
     * Compares bit for bit rather than through {@code equals} for a {@link Float} or a {@link Double}:
     * {@link Float#equals(Object)} folds every {@code NaN} payload together, so a codec that lost one
     * would still pass a round trip written with {@code isEqualTo}.
     */
    private static <T> void assertRoundTripEqual(final String name, final T decoded, final T value) {
        if (value instanceof Float expected) {
            assertThat(Float.floatToRawIntBits((Float) decoded))
                    .as("%s round trip, bit for bit", name)
                    .isEqualTo(Float.floatToRawIntBits(expected));
            return;
        }
        if (value instanceof Double expected) {
            assertThat(Double.doubleToRawLongBits((Double) decoded))
                    .as("%s round trip, bit for bit", name)
                    .isEqualTo(Double.doubleToRawLongBits(expected));
            return;
        }
        assertThat(decoded).as("%s round trip", name).isEqualTo(value);
    }

    /**
     * A seed the codec refuses is skipped rather than failed: canonicity is a claim about byte
     * sequences that are encodings. Only the decode can raise a violation here - an encode answers a
     * value it cannot carry with an {@link IllegalArgumentException}, which is left to fail.
     */
    private static <T> void canonicityHolds(final CodecCase<T> subject) {
        PropertyRunner.check(new Seeds<>(subject.generator(), subject.codec()), seed -> {
            final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
            final ByteBuf reEncoded = Unpooled.buffer();
            try {
                final T decoded;
                try {
                    decoded = subject.codec().decode(PacketBuffer.wrapping(source));
                } catch (final ProtocolViolationException notAnEncoding) {
                    return;
                }
                subject.codec().encode(PacketBuffer.wrapping(reEncoded), decoded);

                assertThat(toArray(reEncoded))
                        .as("%s canonicity, seeded from %s", subject.name(), Arrays.toString(seed.bytes()))
                        .isEqualTo(Arrays.copyOf(seed.bytes(), source.readerIndex()));
            } finally {
                source.release();
                reEncoded.release();
            }
        });
    }

    /**
     * The unperturbed half is excluded on purpose: it always decodes for a well-behaved encoder, so
     * folding it in would report a rate about the generator rather than about the decoder.
     */
    private static <T> double perturbedDecodedFractionOf(final CodecCase<T> subject) {
        final int[] counts = {0, 0};
        final Optional<Falsification<Seed>> outcome =
                PropertyRunner.falsify(new Seeds<>(subject.generator(), subject.codec()), seed -> {
                    if (!seed.perturbed()) {
                        return;
                    }
                    counts[0]++;
                    final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
                    try {
                        subject.codec().decode(PacketBuffer.wrapping(source));
                        counts[1]++;
                    } catch (final ProtocolViolationException rejected) {
                        // Counted by omission: this seed is not an encoding of anything.
                    } finally {
                        source.release();
                    }
                }, PropertyRunner.DEFAULT_SEED, PropertyRunner.DEFAULT_TRIALS);

        assertThat(outcome).as("the measuring property cannot fail").isEmpty();
        return counts[0] == 0 ? 0.0 : (double) counts[1] / counts[0];
    }

    private static <T> int countAC2001Occurrences(final CodecCase<T> subject, final int trials) {
        final int[] count = {0};
        final Optional<Falsification<Seed>> outcome =
                PropertyRunner.falsify(new Seeds<>(subject.generator(), subject.codec()), seed -> {
                    final ByteBuf source = Unpooled.wrappedBuffer(seed.bytes());
                    try {
                        subject.codec().decode(PacketBuffer.wrapping(source));
                    } catch (final ProtocolViolationException violation) {
                        if (violation.getMessage() != null && violation.getMessage().contains("AC2001")) {
                            count[0]++;
                        }
                    } finally {
                        source.release();
                    }
                }, PropertyRunner.DEFAULT_SEED, trials);

        assertThat(outcome).as("the measuring property cannot fail").isEmpty();
        return count[0];
    }

    private static <T> void splitInvarianceHolds(final CodecCase<T> subject) {
        PropertyRunner.check(subject.generator(), value -> {
            final byte[] encoded = encodedBy(subject.codec(), value);

            final CompositeByteBuf fragmented = oneFragmentPerByte(encoded);
            try {
                assertThat(fragmented.numComponents())
                        .as("the fixture has to be genuinely fragmented, or this property proves nothing")
                        .isEqualTo(encoded.length);

                final T decoded = subject.codec().decode(PacketBuffer.wrapping(fragmented));

                assertRoundTripEqual(subject.name() + " decoded from one-byte fragments", decoded, value);
                assertThat(fragmented.readableBytes())
                        .as("%s left a fragment unread", subject.name())
                        .isZero();
            } finally {
                fragmented.release();
            }
        });
    }

    // --- Helpers ---------------------------------------------------------------------------------------

    private static <T> byte[] encodedBy(final Codec<T> codec, final T value) {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            codec.encode(PacketBuffer.wrapping(bytes), value);
            return toArray(bytes);
        } finally {
            bytes.release();
        }
    }

    /**
     * Single-byte components are the strongest fragmentation available: no read can assume two
     * neighboring bytes share a backing array.
     */
    private static CompositeByteBuf oneFragmentPerByte(final byte[] encoded) {
        final CompositeByteBuf fragmented = Unpooled.compositeBuffer(Math.max(1, encoded.length));
        for (final byte single : encoded) {
            fragmented.addComponent(true, Unpooled.wrappedBuffer(new byte[]{single}));
        }
        return fragmented;
    }

    private static String outcomeOf(final Codec<?> codec, final byte[] frame) {
        final ByteBuf bytes = Unpooled.wrappedBuffer(frame.clone());
        try {
            final int before = bytes.readerIndex();
            final Throwable thrown = catchThrowable(() -> codec.decode(PacketBuffer.wrapping(bytes)));
            if (thrown == null) {
                assertThat(bytes.readerIndex() - before)
                        .as("an accepted decode consumed at least one byte rather than looping on none")
                        .isPositive();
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

    private static byte[] toArray(final ByteBuf buffer) {
        final byte[] copy = new byte[buffer.readableBytes()];
        buffer.getBytes(buffer.readerIndex(), copy);
        return copy;
    }

    private static String charactersBetween(final char first, final char last) {
        final StringBuilder characters = new StringBuilder(last - first + 1);
        for (char character = first; character <= last; character++) {
            characters.append(character);
        }
        return characters.toString();
    }

    // --- The cases, and the generators the shared harness does not already have ---------------------------

    /**
     * The {@code perturbed} flag is what lets {@link #perturbedDecodedFractionOf(CodecCase)} measure
     * only the half of the seeds that can say anything about the decoder.
     */
    private record Seed(byte @NotNull [] bytes, boolean perturbed) {
    }

    /**
     * A valid encoding of a generated value, half the time mutated by one of four moves: one byte
     * replaced, one inserted, one deleted, or the leading variable-length group re-spelled longer.
     *
     * <p>Half rather than all, because both halves are needed. The unperturbed half is what keeps the
     * property reaching a decode at all for a codec like {@link Codecs#BOOLEAN}, where 254 of 256
     * bytes are not an encoding; the perturbed half is the only one that can present bytes this
     * codec's own encoder would never emit. Replacement alone would not do: it never changes a seed's
     * length, so it can never turn a one-byte minimal {@code VarInt} - every enum ordinal this module
     * writes - into the longer, non-minimal spelling {@code AC2001} exists to catch.
     */
    private record Seeds<T>(@NotNull Generator<T> values, @NotNull Codec<T> codec) implements Generator<Seed> {

        @Override
        public @NotNull Seed generate(final @NotNull RandomGenerator random) {
            final byte[] valid = encodedBy(this.codec, this.values.generate(random));
            if (valid.length == 0 || random.nextBoolean()) {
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
     * by one byte without changing the value it decodes to. An encoding with no such byte has nothing
     * to pad and is returned unchanged rather than corrupted.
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

    private record CodecCase<T>(@NotNull String name, @NotNull Generator<T> generator, @NotNull Codec<T> codec) {
    }

    /**
     * More than two constants, so that an ordinal is worth encoding rather than being
     * indistinguishable from a boolean.
     */
    private enum TrafficLight {
        RED,
        AMBER,
        GREEN,
        FLASHING_AMBER
    }

    /**
     * One length-bearing field and one number: the smallest composition that can get the boundary
     * between two fields wrong.
     */
    private record Greeting(@NotNull String name, int repeat) {
    }

    private static final class GreetingCodec implements Codec<Greeting> {

        /**
         * Bound to exactly what {@code Generators.strings(WELL_FORMED_CHARACTERS, 32)} can produce -
         * 32 characters of up to three UTF-8 bytes each - so the properties reach this field's own
         * maximum rather than stopping a third of the way to it.
         */
        private static final Codec<String> NAME = Codecs.string(96);

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Greeting value) {
            NAME.encode(buffer, value.name());
            Codecs.VAR_INT.encode(buffer, value.repeat());
        }

        @Override
        public @NotNull Greeting decode(final @NotNull PacketBuffer buffer) {
            return new Greeting(NAME.decode(buffer), Codecs.VAR_INT.decode(buffer));
        }
    }

    /**
     * Shrinks one field at a time, so that a counterexample says which of the two fields matters.
     */
    private record GreetingGenerator(@NotNull Generator<String> names, @NotNull Generator<Integer> repeats)
            implements Generator<Greeting> {

        @Override
        public @NotNull Greeting generate(final @NotNull RandomGenerator random) {
            return new Greeting(this.names.generate(random), this.repeats.generate(random));
        }

        @Override
        public @NotNull List<Greeting> shrink(final @NotNull Greeting value) {
            final List<Greeting> candidates = new ArrayList<>();
            for (final String name : this.names.shrink(value.name())) {
                candidates.add(new Greeting(name, value.repeat()));
            }
            for (final Integer repeat : this.repeats.shrink(value.repeat())) {
                candidates.add(new Greeting(value.name(), repeat));
            }
            return List.copyOf(candidates);
        }
    }

    private enum BooleanGenerator implements Generator<Boolean> {

        INSTANCE;

        @Override
        public @NotNull Boolean generate(final @NotNull RandomGenerator random) {
            return random.nextBoolean();
        }

        @Override
        public @NotNull List<Boolean> shrink(final @NotNull Boolean value) {
            return value ? List.of(false) : List.of();
        }
    }

    /**
     * Expressed through the shared integer generator so that its bias toward small magnitudes is not
     * written a second time. {@link ShortGenerator} does the same.
     */
    private record ByteGenerator(@NotNull Generator<Integer> wider) implements Generator<Byte> {

        @Override
        public @NotNull Byte generate(final @NotNull RandomGenerator random) {
            return this.wider.generate(random).byteValue();
        }

        @Override
        public @NotNull List<Byte> shrink(final @NotNull Byte value) {
            return this.wider.shrink(value.intValue()).stream().map(Integer::byteValue).toList();
        }
    }

    private record ShortGenerator(@NotNull Generator<Integer> wider) implements Generator<Short> {

        @Override
        public @NotNull Short generate(final @NotNull RandomGenerator random) {
            return this.wider.generate(random).shortValue();
        }

        @Override
        public @NotNull List<Short> shrink(final @NotNull Short value) {
            return this.wider.shrink(value.intValue()).stream().map(Integer::shortValue).toList();
        }
    }

    /**
     * Arbitrary bit patterns, so that negative zero, the infinities and the subnormals all occur. A
     * {@code NaN} payload is drawn like any other and is not laundered away: a payload the platform
     * failed to preserve is what canonicity is able to see, as two byte sequences carrying one value.
     * {@link DoubleGenerator} does the same.
     */
    private record FloatGenerator(@NotNull Generator<Integer> bits) implements Generator<Float> {

        @Override
        public @NotNull Float generate(final @NotNull RandomGenerator random) {
            return Float.intBitsToFloat(this.bits.generate(random));
        }

        @Override
        public @NotNull List<Float> shrink(final @NotNull Float value) {
            return this.bits.shrink(Float.floatToRawIntBits(value)).stream()
                    .map(Float::intBitsToFloat)
                    .toList();
        }
    }

    private record DoubleGenerator(@NotNull Generator<Long> bits) implements Generator<Double> {

        @Override
        public @NotNull Double generate(final @NotNull RandomGenerator random) {
            return Double.longBitsToDouble(this.bits.generate(random));
        }

        @Override
        public @NotNull List<Double> shrink(final @NotNull Double value) {
            return this.bits.shrink(Double.doubleToRawLongBits(value)).stream()
                    .map(Double::longBitsToDouble)
                    .toList();
        }
    }

    private record EnumGenerator<E extends Enum<E>>(E @NotNull [] constants) implements Generator<E> {

        @Override
        public @NotNull E generate(final @NotNull RandomGenerator random) {
            return this.constants[random.nextInt(this.constants.length)];
        }

        @Override
        public @NotNull List<E> shrink(final @NotNull E value) {
            if (value.ordinal() == 0) {
                return List.of();
            }
            final Set<E> candidates = new LinkedHashSet<>(2);
            candidates.add(this.constants[0]);
            candidates.add(this.constants[value.ordinal() - 1]);
            candidates.remove(value);
            return List.copyOf(candidates);
        }
    }
}
