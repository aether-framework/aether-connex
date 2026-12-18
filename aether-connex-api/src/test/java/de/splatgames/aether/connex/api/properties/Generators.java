package de.splatgames.aether.connex.api.properties;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.random.RandomGenerator;

/**
 * The generators this project has a use for: an int over a range, a long over a range, a string over
 * an alphabet and a byte array.
 *
 * <p>There are four of them and there will be a fifth when a test needs one. A catalog of
 * generators written before anything generates from them is a catalog nobody maintains.
 *
 * <h2>Why the draw is not uniform</h2>
 *
 * <p>A uniform draw over the whole of {@code long} produces a value below 128 roughly once every
 * 5.4e16 trials, which would leave a property over a variable-length integer encoding testing the
 * ten-byte case a thousand times and the one-byte case never. Half of every draw is therefore
 * pulled toward the value in range closest to zero by an arithmetic shift of a uniformly chosen
 * width, which spreads the draws across all magnitudes while keeping the other half uniform, and
 * which cannot leave the range because a shift only ever moves an offset toward zero.
 *
 * <p>This is a bias, and it is deliberate: it makes the small cases reachable at the cost of no
 * longer sampling the range evenly. A property that needs an even sample of a range is not one this
 * class serves today.
 */
public final class Generators {

    private Generators() {
    }

    /**
     * Returns a generator of {@code int} values within the inclusive range, shrinking toward zero.
     *
     * @param min the smallest value that may be generated
     * @param max the largest value that may be generated, at least {@code min}
     * @return the generator
     * @throws IllegalArgumentException if {@code max} is smaller than {@code min}
     */
    @NotNull
    public static Generator<Integer> integers(final int min, final int max) {
        requireOrderedRange(min, max);
        return new IntegerGenerator(min, max);
    }

    /**
     * Returns a generator of {@code long} values within the inclusive range, shrinking toward zero.
     *
     * <p>The whole of {@code long} is written as {@code longs(Long.MIN_VALUE, Long.MAX_VALUE)}. Any
     * other range wider than {@code Long.MAX_VALUE} values is rejected rather than silently
     * narrowed, because its width cannot be represented and every draw from it would be skewed.
     *
     * @param min the smallest value that may be generated
     * @param max the largest value that may be generated, at least {@code min}
     * @return the generator
     * @throws IllegalArgumentException if {@code max} is smaller than {@code min}, or if the range is
     *                                  too wide to represent and is not the whole of {@code long}
     */
    @NotNull
    public static Generator<Long> longs(final long min, final long max) {
        requireOrderedRange(min, max);
        if (!isWholeLongRange(min, max) && max - min + 1L <= 0L) {
            throw new IllegalArgumentException(
                    "a range wider than Long.MAX_VALUE values must be the whole of long: [" + min + ", " + max + "]");
        }
        return new LongGenerator(min, max);
    }

    /**
     * Returns a generator of strings built from the given alphabet, shrinking first by dropping
     * characters and then by simplifying the ones that remain.
     *
     * <p>The alphabet is the caller's, not a default, because the characters a value may contain are
     * a property of what is being tested: a writer that refuses an unpaired surrogate must not be
     * handed one by the generator, or every trial reports the generator's mistake instead of the
     * subject's.
     *
     * @param alphabet the characters a generated string may contain, duplicates ignored
     * @param maxLength the longest string that may be generated, zero or more
     * @return the generator
     * @throws IllegalArgumentException if the alphabet is empty or the maximum length is negative
     */
    @NotNull
    public static Generator<String> strings(final @NotNull String alphabet, final int maxLength) {
        if (alphabet.isEmpty()) {
            throw new IllegalArgumentException("a string generator needs at least one character to draw from");
        }
        requireNonNegativeLength(maxLength);
        return new StringGenerator(alphabet, maxLength);
    }

    /**
     * Returns a generator of byte arrays of any length up to the maximum, every byte uniform over all
     * 256 values, shrinking first by dropping elements and then by simplifying the ones that remain.
     *
     * @param maxLength the longest array that may be generated, zero or more
     * @return the generator
     * @throws IllegalArgumentException if the maximum length is negative
     */
    @NotNull
    public static Generator<byte[]> byteArrays(final int maxLength) {
        requireNonNegativeLength(maxLength);
        return new ByteArrayGenerator(maxLength);
    }

    private static void requireOrderedRange(final long min, final long max) {
        if (min > max) {
            throw new IllegalArgumentException("an empty range generates nothing: [" + min + ", " + max + "]");
        }
    }

    private static void requireNonNegativeLength(final int maxLength) {
        if (maxLength < 0) {
            throw new IllegalArgumentException("a maximum length cannot be negative: " + maxLength);
        }
    }

    private static boolean isWholeLongRange(final long min, final long max) {
        return min == Long.MIN_VALUE && max == Long.MAX_VALUE;
    }

    /**
     * Returns the value in the range closest to zero, which is what every number in that range
     * shrinks toward. Zero itself whenever the range contains it.
     *
     * @param min the smallest value in the range
     * @param max the largest value in the range
     * @return the simplest value the range holds
     */
    private static long anchorOf(final long min, final long max) {
        if (min > 0L) {
            return min;
        }
        if (max < 0L) {
            return max;
        }
        return 0L;
    }

    private static long drawInRange(final long min, final long max, final @NotNull RandomGenerator random) {
        final long uniform = isWholeLongRange(min, max)
                ? random.nextLong()
                : min + random.nextLong(max - min + 1L);
        if (random.nextBoolean()) {
            return uniform;
        }
        final long anchor = anchorOf(min, max);
        return anchor + ((uniform - anchor) >> random.nextInt(Long.SIZE));
    }

    private static @NotNull List<Long> shrinkTowardAnchor(final long value, final long min, final long max) {
        final long anchor = anchorOf(min, max);
        if (value == anchor) {
            return List.of();
        }
        final Set<Long> candidates = new LinkedHashSet<>(4);
        candidates.add(anchor);
        candidates.add(anchor + (value - anchor) / 2L);
        candidates.add(value - Long.signum(value - anchor));
        candidates.remove(value);
        return List.copyOf(candidates);
    }

    /**
     * An {@code int} range, expressed through the {@code long} draw so that the bias toward small
     * magnitudes is written down once.
     */
    private record IntegerGenerator(int min, int max) implements Generator<Integer> {

        @Override
        public @NotNull Integer generate(final @NotNull RandomGenerator random) {
            return (int) drawInRange(this.min, this.max, random);
        }

        @Override
        public @NotNull List<Integer> shrink(final @NotNull Integer value) {
            return shrinkTowardAnchor(value, this.min, this.max).stream()
                    .map(Long::intValue)
                    .toList();
        }
    }

    private record LongGenerator(long min, long max) implements Generator<Long> {

        @Override
        public @NotNull Long generate(final @NotNull RandomGenerator random) {
            return drawInRange(this.min, this.max, random);
        }

        @Override
        public @NotNull List<Long> shrink(final @NotNull Long value) {
            return shrinkTowardAnchor(value, this.min, this.max);
        }
    }

    /**
     * Strings over a sorted alphabet. Sorted because a character is simplified by moving it to the
     * front of the alphabet, and "the front" has to mean something a reader can predict: the
     * smallest character the caller allowed.
     */
    private static final class StringGenerator implements Generator<String> {

        private final char[] alphabet;
        private final int maxLength;

        private StringGenerator(final @NotNull String alphabet, final int maxLength) {
            final char[] sorted = alphabet.toCharArray();
            Arrays.sort(sorted);
            int distinct = 0;
            for (int index = 0; index < sorted.length; index++) {
                if (index == 0 || sorted[index] != sorted[index - 1]) {
                    sorted[distinct++] = sorted[index];
                }
            }
            this.alphabet = Arrays.copyOf(sorted, distinct);
            this.maxLength = maxLength;
        }

        @Override
        public @NotNull String generate(final @NotNull RandomGenerator random) {
            final int length = random.nextInt(this.maxLength + 1);
            final StringBuilder text = new StringBuilder(length);
            for (int index = 0; index < length; index++) {
                text.append(this.alphabet[random.nextInt(this.alphabet.length)]);
            }
            return text.toString();
        }

        @Override
        public @NotNull List<String> shrink(final @NotNull String value) {
            if (value.isEmpty()) {
                return List.of();
            }
            final Set<String> candidates = new LinkedHashSet<>();
            final int length = value.length();
            candidates.add(value.substring(0, length / 2));
            candidates.add(value.substring(length / 2));
            for (int index = 0; index < length; index++) {
                candidates.add(value.substring(0, index) + value.substring(index + 1));
            }
            for (int index = 0; index < length; index++) {
                final char simplest = this.alphabet[0];
                if (value.charAt(index) != simplest && isInAlphabet(value.charAt(index))) {
                    candidates.add(value.substring(0, index) + simplest + value.substring(index + 1));
                }
            }
            candidates.remove(value);
            return List.copyOf(candidates);
        }

        private boolean isInAlphabet(final char character) {
            return Arrays.binarySearch(this.alphabet, character) >= 0;
        }
    }

    private static final class ByteArrayGenerator implements Generator<byte[]> {

        private final int maxLength;

        private ByteArrayGenerator(final int maxLength) {
            this.maxLength = maxLength;
        }

        @Override
        public byte @NotNull [] generate(final @NotNull RandomGenerator random) {
            final byte[] bytes = new byte[random.nextInt(this.maxLength + 1)];
            random.nextBytes(bytes);
            return bytes;
        }

        @Override
        public @NotNull List<byte[]> shrink(final byte @NotNull [] value) {
            if (value.length == 0) {
                return List.of();
            }
            final List<byte[]> candidates = new ArrayList<>();
            candidates.add(Arrays.copyOfRange(value, 0, value.length / 2));
            candidates.add(Arrays.copyOfRange(value, value.length / 2, value.length));
            for (int index = 0; index < value.length; index++) {
                candidates.add(withoutElementAt(value, index));
            }
            for (int index = 0; index < value.length; index++) {
                if (value[index] != 0) {
                    candidates.add(withElementReplaced(value, index, (byte) 0));
                    candidates.add(withElementReplaced(value, index, (byte) (value[index] / 2)));
                }
            }
            candidates.removeIf(candidate -> Arrays.equals(candidate, value));
            return List.copyOf(candidates);
        }

        private static byte[] withoutElementAt(final byte[] value, final int index) {
            final byte[] shorter = new byte[value.length - 1];
            System.arraycopy(value, 0, shorter, 0, index);
            System.arraycopy(value, index + 1, shorter, index, value.length - index - 1);
            return shorter;
        }

        private static byte[] withElementReplaced(final byte[] value, final int index, final byte replacement) {
            final byte[] simpler = value.clone();
            simpler[index] = replacement;
            return simpler;
        }
    }
}
