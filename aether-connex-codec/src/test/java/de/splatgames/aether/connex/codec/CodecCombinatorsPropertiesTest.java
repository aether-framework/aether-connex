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
import java.util.function.ToIntFunction;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Round trip, canonicity and split invariance, over every composition in {@link CodecCombinators}.
 *
 * <p>Canonicity is seeded from bytes rather than from values, which is the only form of it with any
 * strength - see {@link CodecsPropertiesTest} for the argument and for the four seed-mutating moves.
 * Progress cannot be checked at this layer either; what stands in its place is
 * {@link #everyCompositionAnswersArbitraryBytesWithAValueOrAViolationAndNothingElse()}, which also
 * asserts that an accepted decode consumed at least one byte.
 *
 * <p>The generators are sized against the limits rather than merely below them: a property over a
 * list bound at eight elements proves nothing about the eighth if the generator never draws more than
 * four, and the same holds one level down. That is checked rather than assumed, in
 * {@link #everyGeneratorReachesTheLimitOfTheCodecItIsCheckedAgainst()}.
 *
 * <p>A composition added to this module belongs in {@link #EVERY_COMPOSITION}.
 */
class CodecCombinatorsPropertiesTest {

    private static final int VAR_INT_MAX_VALUE = 2_097_151;

    private static final int ZIG_ZAG_VAR_INT_MAX_VALUE = 1_048_575;

    private static final int ZIG_ZAG_VAR_INT_MIN_VALUE = -1_048_576;

    /**
     * One-byte characters only, so that a string of {@link #NAME_MAX_LENGTH} characters is a string of
     * exactly that many encoded bytes and the inner codec's maximum is a boundary a generated value
     * can stand on. The multi-byte cases belong to {@link CodecsPropertiesTest}.
     */
    private static final String NAME_CHARACTERS = "abcXYZ019 -_";

    private static final int NAME_MAX_LENGTH = 16;

    private static final int LIST_MAX_ELEMENTS = 8;

    private static final int MAP_MAX_ENTRIES = 6;

    private static final int NESTED_LIST_MAX_ELEMENTS = 4;

    /**
     * Borrowed for its shrinker alone: a counterexample to canonicity is a byte sequence, and the
     * simpler sequence that still breaks it is the one worth reporting.
     */
    private static final Generator<byte[]> ARBITRARY_BYTES = Generators.byteArrays(1);

    private static final Codec<String> NAME = CodecCombinators.declaring(Codecs.string(NAME_MAX_LENGTH), 1);

    private static final Codec<Integer> COUNT = CodecCombinators.declaring(Codecs.VAR_INT, 1);

    private static final Codec<Integer> OFFSET = CodecCombinators.declaring(Codecs.VAR_INT_ZIG_ZAG, 1);

    private static final Generator<String> NAMES = Generators.strings(NAME_CHARACTERS, NAME_MAX_LENGTH);

    private static final Generator<Integer> COUNTS = Generators.integers(0, VAR_INT_MAX_VALUE);

    private static final Generator<Integer> OFFSETS =
            Generators.integers(ZIG_ZAG_VAR_INT_MIN_VALUE, ZIG_ZAG_VAR_INT_MAX_VALUE);

    private static final Generator<List<String>> NAME_LISTS = new ListGenerator<>(NAMES, LIST_MAX_ELEMENTS);

    private static final Generator<Map<String, Integer>> SCORE_MAPS =
            new MapGenerator<>(NAMES, COUNTS, MAP_MAX_ENTRIES);

    private static final Generator<Greeting> GREETINGS = new GreetingGenerator(NAMES, COUNTS);

    private static final Generator<List<Greeting>> GREETING_LISTS =
            new ListGenerator<>(GREETINGS, NESTED_LIST_MAX_ELEMENTS);

    private static final Codec<Greeting> GREETING =
            CodecCombinators.record2(NAME, Greeting::name, COUNT, Greeting::repeat, Greeting::new);

    private static final Codec<List<String>> NAME_LIST = CodecCombinators.list(NAME, LIST_MAX_ELEMENTS);

    private static final Codec<Map<String, Integer>> SCORE_MAP =
            CodecCombinators.map(NAME, COUNT, MAP_MAX_ENTRIES);

    private static final Codec<List<Greeting>> GREETING_LIST =
            CodecCombinators.list(GREETING, NESTED_LIST_MAX_ELEMENTS);

    private static final Codec<Shape> SHAPE = CodecCombinators.union(ShapeKind.class, Shape::kind,
            Map.of(ShapeKind.CIRCLE, new CodecCombinators.UnionCase<>(Circle.class,
                            CodecCombinators.declaring(new CircleCodec(), 1)),
                    ShapeKind.SQUARE, new CodecCombinators.UnionCase<>(Square.class,
                            CodecCombinators.record2(NAME, Square::label, COUNT, Square::side, Square::new)),
                    ShapeKind.POINT, new CodecCombinators.UnionCase<>(Point.class,
                            CodecCombinators.record2(OFFSET, Point::x, OFFSET, Point::y, Point::new))));

    private static final List<CodecCase<?>> EVERY_COMPOSITION = List.<CodecCase<?>>of(
            new CodecCase<>("list(string(16), 8)", NAME_LISTS, NAME_LIST),
            new CodecCase<>("map(string(16), VAR_INT, 6)", SCORE_MAPS, SCORE_MAP),
            new CodecCase<>("optional(VAR_INT)", new OptionalGenerator<>(COUNTS),
                    CodecCombinators.optional(COUNT)),
            new CodecCase<>("union(ShapeKind, circle | square | point)", new ShapeGenerator(NAMES, COUNTS, OFFSETS),
                    SHAPE),
            new CodecCase<>("record2(string(16), VAR_INT)", GREETINGS, GREETING),
            new CodecCase<>("record3(string(16), VAR_INT, VAR_INT_ZIG_ZAG)",
                    new PlacementGenerator(NAMES, COUNTS, OFFSETS),
                    CodecCombinators.record3(NAME, Placement::name, COUNT, Placement::repeat, OFFSET,
                            Placement::offset, Placement::new)),
            new CodecCase<>("list(record2(string(16), VAR_INT), 4)", GREETING_LISTS, GREETING_LIST));

    // --- The three properties -------------------------------------------------------------------------

    @Test
    void everyCompositionDecodesAnEncodedValueBackToTheOriginalAndConsumesExactlyItsBytes() {
        for (final CodecCase<?> subject : EVERY_COMPOSITION) {
            roundTripHolds(subject);
        }
    }

    @Test
    void everyCompositionReEncodesADecodedValueIntoExactlyTheBytesItWasDecodedFrom() {
        for (final CodecCase<?> subject : EVERY_COMPOSITION) {
            canonicityHolds(subject);
        }
    }

    @Test
    void everyCompositionsPerturbedSeedsReachADecodeAtARateWorthReporting() {
        final Map<String, Double> perturbedDecodedRate = new LinkedHashMap<>();
        for (final CodecCase<?> subject : EVERY_COMPOSITION) {
            perturbedDecodedRate.put(subject.name(), perturbedDecodedFractionOf(subject));
        }

        System.out.println("Perturbed-seed decode rate per composition: " + perturbedDecodedRate);
        assertThat(perturbedDecodedRate)
                .as("every composition reports a rate, and every rate is a fraction")
                .hasSameSizeAs(EVERY_COMPOSITION)
                .allSatisfy((name, fraction) -> assertThat(fraction).as(name).isBetween(0.0, 1.0));
    }

    @Test
    void theByteSeededPropertyReachesAC2001ForEveryCompositionBeginningWithAVariableLengthGroup() {
        final Set<String> compositionsWithALeadingVariableLengthGroup = Set.of(
                "list(string(16), 8)", "map(string(16), VAR_INT, 6)",
                "union(ShapeKind, circle | square | point)", "record2(string(16), VAR_INT)",
                "record3(string(16), VAR_INT, VAR_INT_ZIG_ZAG)", "list(record2(string(16), VAR_INT), 4)");
        for (final CodecCase<?> subject : EVERY_COMPOSITION) {
            if (!compositionsWithALeadingVariableLengthGroup.contains(subject.name())) {
                continue;
            }
            assertThat(countAC2001Occurrences(subject, 20_000))
                    .as("%s: AC2001 is reachable from the byte-seeded property", subject.name())
                    .isGreaterThan(0);
        }
    }

    @Test
    void everyCompositionDecodesTheSameValueFromOneFragmentPerByteAsFromOneContiguousRun() {
        for (final CodecCase<?> subject : EVERY_COMPOSITION) {
            splitInvarianceHolds(subject);
        }
    }

    @Test
    void everyCompositionAnswersArbitraryBytesWithAValueOrAViolationAndNothingElse() {
        PropertyRunner.check(Generators.byteArrays(24), frame -> {
            for (final CodecCase<?> subject : EVERY_COMPOSITION) {
                assertThat(outcomeOf(subject.codec(), frame))
                        .as("%s given %d arbitrary bytes", subject.name(), frame.length)
                        .isIn("decoded", "rejected");
            }
        });
    }

    // --- The generators reach the limits they are checked against -------------------------------------

    @Test
    void everyGeneratorReachesTheLimitOfTheCodecItIsCheckedAgainst() {
        assertThat(largestSeen(NAMES, String::length))
                .as("a name of exactly the string codec's maximum in bytes")
                .isEqualTo(NAME_MAX_LENGTH);
        assertThat(largestSeen(NAME_LISTS, List::size))
                .as("a list of exactly the list codec's maximum")
                .isEqualTo(LIST_MAX_ELEMENTS);
        assertThat(largestSeen(SCORE_MAPS, Map::size))
                .as("a map of exactly the map codec's maximum")
                .isEqualTo(MAP_MAX_ENTRIES);
        assertThat(largestSeen(GREETING_LISTS, List::size))
                .as("a nested list of exactly its maximum")
                .isEqualTo(NESTED_LIST_MAX_ELEMENTS);
        assertThat(largestSeen(NAME_LISTS, longestNameIn()))
                .as("a name of the string codec's maximum inside a list, which is the composition")
                .isEqualTo(NAME_MAX_LENGTH);
    }

    @Test
    void everyCodecUnderTestRefusesOneMoreThanTheLargestValueItsGeneratorReaches() {
        final ByteBuf bytes = Unpooled.buffer();
        try {
            final PacketBuffer buffer = PacketBuffer.wrapping(bytes);

            assertThatThrownBy(() -> NAME.encode(buffer, "x".repeat(NAME_MAX_LENGTH + 1)))
                    .as("the string codec's own maximum is exactly what the name generator reaches")
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> NAME_LIST.encode(buffer, namesOfSize(LIST_MAX_ELEMENTS + 1)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> SCORE_MAP.encode(buffer, scoresOfSize(MAP_MAX_ENTRIES + 1)))
                    .isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> GREETING_LIST.encode(buffer, greetingsOfSize(NESTED_LIST_MAX_ELEMENTS + 1)))
                    .isInstanceOf(IllegalArgumentException.class);

            assertThat(bytes.readableBytes())
                    .as("every one of those refusals happened before a byte was written")
                    .isZero();
        } finally {
            bytes.release();
        }
    }

    @Test
    void theUnionGeneratorReachesEveryOneOfItsCases() {
        final Set<ShapeKind> seen = new LinkedHashSet<>();
        final Optional<Falsification<Shape>> outcome = PropertyRunner.falsify(
                new ShapeGenerator(NAMES, COUNTS, OFFSETS), shape -> seen.add(shape.kind()),
                PropertyRunner.DEFAULT_SEED, PropertyRunner.DEFAULT_TRIALS);

        assertThat(outcome).as("the recording property cannot fail").isEmpty();
        assertThat(seen).containsExactlyInAnyOrder(ShapeKind.values());
    }

    // --- The properties, written once each ------------------------------------------------------------

    private static <T> void roundTripHolds(final CodecCase<T> subject) {
        PropertyRunner.check(subject.generator(), value -> {
            final ByteBuf bytes = Unpooled.buffer();
            try {
                subject.codec().encode(PacketBuffer.wrapping(bytes), value);
                final int written = bytes.readableBytes();
                final T decoded = subject.codec().decode(PacketBuffer.wrapping(bytes));

                assertThat(decoded).as("%s round trip", subject.name()).isEqualTo(value);
                assertThat(written - bytes.readableBytes())
                        .as("%s consumed all of the %d bytes it wrote", subject.name(), written)
                        .isEqualTo(written);
            } finally {
                bytes.release();
            }
        });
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

                assertThat(decoded).as("%s decoded from one-byte fragments", subject.name()).isEqualTo(value);
                assertThat(fragmented.readableBytes())
                        .as("%s left a fragment unread", subject.name())
                        .isZero();
            } finally {
                fragmented.release();
            }
        });
    }

    // --- Helpers ---------------------------------------------------------------------------------------

    /**
     * Draws under the same seed and trial count the properties themselves use, so a limit reported as
     * reached really was reached by the values the properties saw.
     */
    private static <T> int largestSeen(final Generator<T> generator, final ToIntFunction<T> measure) {
        final int[] largest = {Integer.MIN_VALUE};
        final Optional<Falsification<T>> outcome = PropertyRunner.falsify(generator,
                value -> largest[0] = Math.max(largest[0], measure.applyAsInt(value)),
                PropertyRunner.DEFAULT_SEED, PropertyRunner.DEFAULT_TRIALS);

        assertThat(outcome).as("the measuring property cannot fail").isEmpty();
        return largest[0];
    }

    private static ToIntFunction<List<String>> longestNameIn() {
        return names -> names.stream().mapToInt(String::length).max().orElse(0);
    }

    private static List<String> namesOfSize(final int size) {
        final List<String> names = new ArrayList<>(size);
        for (int index = 0; index < size; index++) {
            names.add("name" + index);
        }
        return names;
    }

    private static Map<String, Integer> scoresOfSize(final int size) {
        final Map<String, Integer> scores = new LinkedHashMap<>();
        for (int index = 0; index < size; index++) {
            scores.put("name" + index, index);
        }
        return scores;
    }

    private static List<Greeting> greetingsOfSize(final int size) {
        final List<Greeting> greetings = new ArrayList<>(size);
        for (int index = 0; index < size; index++) {
            greetings.add(new Greeting("name" + index, index));
        }
        return greetings;
    }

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

    // --- The cases, and the generators the shared harness does not already have -------------------------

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
     * property reaching a decode at all for a composition like {@code optional}, whose presence byte
     * has 254 spellings that are not an encoding; the perturbed half is the only one that can present
     * bytes this codec's own encoder would never emit. Replacement alone would not do: it never
     * changes a seed's length, so it can never turn a one-byte minimal count, tag or ordinal into the
     * longer, non-minimal spelling {@code AC2001} exists to catch.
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
     * Shrinks by dropping elements first and simplifying what remains second, which is the order that
     * makes a counterexample readable: the shortest list that still fails, then the simplest elements
     * in it.
     */
    private record ListGenerator<T>(@NotNull Generator<T> element, int maxLength) implements Generator<List<T>> {

        @Override
        public @NotNull List<T> generate(final @NotNull RandomGenerator random) {
            final int length = random.nextInt(this.maxLength + 1);
            final List<T> values = new ArrayList<>(length);
            for (int index = 0; index < length; index++) {
                values.add(this.element.generate(random));
            }
            return List.copyOf(values);
        }

        @Override
        public @NotNull List<List<T>> shrink(final @NotNull List<T> value) {
            if (value.isEmpty()) {
                return List.of();
            }
            final Set<List<T>> candidates = new LinkedHashSet<>();
            candidates.add(List.copyOf(value.subList(0, value.size() / 2)));
            candidates.add(List.copyOf(value.subList(value.size() / 2, value.size())));
            for (int index = 0; index < value.size(); index++) {
                final List<T> shorter = new ArrayList<>(value);
                shorter.remove(index);
                candidates.add(List.copyOf(shorter));
            }
            for (int index = 0; index < value.size(); index++) {
                for (final T simpler : this.element.shrink(value.get(index))) {
                    final List<T> simplified = new ArrayList<>(value);
                    simplified.set(index, simpler);
                    candidates.add(List.copyOf(simplified));
                }
            }
            candidates.remove(value);
            return List.copyOf(candidates);
        }
    }

    /**
     * Redraws on a colliding key rather than accepting a smaller map, so that a map generated for six
     * entries usually has six.
     */
    private record MapGenerator<K, V>(@NotNull Generator<K> keys, @NotNull Generator<V> values, int maxEntries)
            implements Generator<Map<K, V>> {

        @Override
        public @NotNull Map<K, V> generate(final @NotNull RandomGenerator random) {
            final int size = random.nextInt(this.maxEntries + 1);
            final Map<K, V> entries = new LinkedHashMap<>();
            for (int attempt = 0; attempt < size * 8 + 8 && entries.size() < size; attempt++) {
                entries.putIfAbsent(this.keys.generate(random), this.values.generate(random));
            }
            return entries;
        }

        @Override
        public @NotNull List<Map<K, V>> shrink(final @NotNull Map<K, V> value) {
            if (value.isEmpty()) {
                return List.of();
            }
            final List<Map<K, V>> candidates = new ArrayList<>();
            for (final K key : value.keySet()) {
                final Map<K, V> smaller = new LinkedHashMap<>(value);
                smaller.remove(key);
                candidates.add(smaller);
            }
            for (final Map.Entry<K, V> entry : value.entrySet()) {
                for (final V simpler : this.values.shrink(entry.getValue())) {
                    final Map<K, V> simplified = new LinkedHashMap<>(value);
                    simplified.put(entry.getKey(), simpler);
                    candidates.add(simplified);
                }
            }
            candidates.removeIf(candidate -> candidate.equals(value));
            return List.copyOf(candidates);
        }
    }

    private record OptionalGenerator<T>(@NotNull Generator<T> element) implements Generator<Optional<T>> {

        @Override
        public @NotNull Optional<T> generate(final @NotNull RandomGenerator random) {
            return random.nextBoolean() ? Optional.of(this.element.generate(random)) : Optional.empty();
        }

        @Override
        public @NotNull List<Optional<T>> shrink(final @NotNull Optional<T> value) {
            if (value.isEmpty()) {
                return List.of();
            }
            final List<Optional<T>> candidates = new ArrayList<>();
            candidates.add(Optional.empty());
            for (final T simpler : this.element.shrink(value.get())) {
                candidates.add(Optional.of(simpler));
            }
            return List.copyOf(candidates);
        }
    }

    /**
     * Shrinks one field at a time, so that a counterexample says which of the fields matters.
     * {@link PlacementGenerator} and {@link ShapeGenerator} do the same.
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

    private record PlacementGenerator(@NotNull Generator<String> names, @NotNull Generator<Integer> repeats,
                                      @NotNull Generator<Integer> offsets) implements Generator<Placement> {

        @Override
        public @NotNull Placement generate(final @NotNull RandomGenerator random) {
            return new Placement(this.names.generate(random), this.repeats.generate(random),
                    this.offsets.generate(random));
        }

        @Override
        public @NotNull List<Placement> shrink(final @NotNull Placement value) {
            final List<Placement> candidates = new ArrayList<>();
            for (final String name : this.names.shrink(value.name())) {
                candidates.add(new Placement(name, value.repeat(), value.offset()));
            }
            for (final Integer repeat : this.repeats.shrink(value.repeat())) {
                candidates.add(new Placement(value.name(), repeat, value.offset()));
            }
            for (final Integer offset : this.offsets.shrink(value.offset())) {
                candidates.add(new Placement(value.name(), value.repeat(), offset));
            }
            return List.copyOf(candidates);
        }
    }

    /**
     * Draws the three cases evenly, so that no case of the union goes untested.
     */
    private record ShapeGenerator(@NotNull Generator<String> names, @NotNull Generator<Integer> counts,
                                  @NotNull Generator<Integer> offsets) implements Generator<Shape> {

        @Override
        public @NotNull Shape generate(final @NotNull RandomGenerator random) {
            return switch (random.nextInt(ShapeKind.values().length)) {
                case 0 -> new Circle(this.counts.generate(random));
                case 1 -> new Square(this.names.generate(random), this.counts.generate(random));
                default -> new Point(this.offsets.generate(random), this.offsets.generate(random));
            };
        }

        @Override
        public @NotNull List<Shape> shrink(final @NotNull Shape value) {
            final List<Shape> candidates = new ArrayList<>();
            switch (value) {
                case Circle circle -> {
                    for (final Integer radius : this.counts.shrink(circle.radius())) {
                        candidates.add(new Circle(radius));
                    }
                }
                case Square square -> {
                    candidates.add(new Circle(0));
                    for (final String label : this.names.shrink(square.label())) {
                        candidates.add(new Square(label, square.side()));
                    }
                    for (final Integer side : this.counts.shrink(square.side())) {
                        candidates.add(new Square(square.label(), side));
                    }
                }
                case Point point -> {
                    candidates.add(new Circle(0));
                    for (final Integer x : this.offsets.shrink(point.x())) {
                        candidates.add(new Point(x, point.y()));
                    }
                    for (final Integer y : this.offsets.shrink(point.y())) {
                        candidates.add(new Point(point.x(), y));
                    }
                }
            }
            candidates.removeIf(value::equals);
            return List.copyOf(candidates);
        }
    }

    /**
     * Three constants, so that the tag is worth encoding rather than being indistinguishable from a
     * presence flag.
     */
    private enum ShapeKind {
        CIRCLE,
        SQUARE,
        POINT
    }

    private sealed interface Shape permits Circle, Square, Point {

        @NotNull
        ShapeKind kind();
    }

    private record Circle(int radius) implements Shape {

        @Override
        public @NotNull ShapeKind kind() {
            return ShapeKind.CIRCLE;
        }
    }

    private record Square(@NotNull String label, int side) implements Shape {

        @Override
        public @NotNull ShapeKind kind() {
            return ShapeKind.SQUARE;
        }
    }

    private record Point(int x, int y) implements Shape {

        @Override
        public @NotNull ShapeKind kind() {
            return ShapeKind.POINT;
        }
    }

    private record Greeting(@NotNull String name, int repeat) {
    }

    private record Placement(@NotNull String name, int repeat, int offset) {
    }

    /**
     * A case written by hand, so that the union the properties run against mixes composed cases with
     * hand-written ones.
     */
    private static final class CircleCodec implements Codec<Circle> {

        @Override
        public void encode(final @NotNull PacketBuffer buffer, final @NotNull Circle value) {
            buffer.writeVarInt(value.radius());
        }

        @Override
        public @NotNull Circle decode(final @NotNull PacketBuffer buffer) {
            return new Circle(buffer.readVarInt());
        }
    }
}
