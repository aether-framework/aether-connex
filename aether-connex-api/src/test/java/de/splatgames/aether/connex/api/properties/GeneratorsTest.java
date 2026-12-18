package de.splatgames.aether.connex.api.properties;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * What the four generators draw, and what their shrinkers do with a counterexample.
 *
 * <p>The shrinkers are checked through {@link PropertyRunner} rather than by calling
 * {@link Generator#shrink} directly, because a list of candidates proves nothing on its own: what
 * matters is the value a reader is finally shown, which is the end of the greedy walk over those
 * candidates and not any single step of it.
 */
class GeneratorsTest {

    private static final long A_FIXED_SEED = 20260101L;

    private static final int ENOUGH_TRIALS = 500;

    @Test
    void anIntegerCounterexampleIsShrunkTowardZero() {
        final Falsification<Integer> falsification = PropertyRunner.falsify(
                        Generators.integers(-1_000_000, 1_000_000),
                        value -> assertThat(Math.abs(value)).isLessThan(10),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.smallestFailingValue()).isIn(10, -10);
    }

    @Test
    void anIntegerCounterexampleIsShrunkTowardTheEndOfItsRangeNearestZeroWhenTheRangeExcludesZero() {
        final Falsification<Integer> falsification = PropertyRunner.falsify(
                        Generators.integers(500, 1_000),
                        value -> assertThat(value).isLessThan(0),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.smallestFailingValue())
                .as("500 is the simplest value this generator can produce")
                .isEqualTo(500);
    }

    @Test
    void aLongCounterexampleIsShrunkTowardZeroAcrossTheWholeRangeOfLong() {
        final Falsification<Long> falsification = PropertyRunner.falsify(
                        Generators.longs(Long.MIN_VALUE, Long.MAX_VALUE),
                        value -> assertThat(value).isLessThan(1_000L),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.smallestFailingValue()).isEqualTo(1_000L);
    }

    @Test
    void aByteArrayCounterexampleIsShrunkToTheSingleByteThatCausesTheFailure() {
        final Falsification<byte[]> falsification = PropertyRunner.falsify(
                        Generators.byteArrays(16),
                        value -> assertThat(value).doesNotContain((byte) 42),
                        A_FIXED_SEED,
                        2_000)
                .orElseThrow();

        assertThat(falsification.smallestFailingValue()).containsExactly((byte) 42);
        assertThat(falsification.firstFailingValue())
                .as("the array the run stumbled on carried more than the byte that mattered")
                .hasSizeGreaterThan(1);
    }

    @Test
    void aStringCounterexampleIsShrunkInLengthAndThenInTheCharactersThatRemain() {
        final Falsification<String> falsification = PropertyRunner.falsify(
                        Generators.strings("abcXYZ", 8),
                        value -> assertThat(value.length()).isLessThan(3),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.smallestFailingValue())
                .as("three characters is the shortest failing length, and X is the simplest character "
                        + "the alphabet holds")
                .isEqualTo("XXX");
    }

    @Test
    void aStringShrinksOnlyToCharactersItsAlphabetAllows() {
        final Falsification<String> falsification = PropertyRunner.falsify(
                        Generators.strings("qrs", 8),
                        value -> assertThat(value).isEmpty(),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.smallestFailingValue()).isEqualTo("q");
    }

    @Test
    void everyGeneratedIntegerLiesInsideTheRequestedRange() {
        assertThat(draw(Generators.integers(-7, 11), 5_000))
                .isNotEmpty()
                .allSatisfy(value -> assertThat(value).isBetween(-7, 11));
    }

    @Test
    void everyGeneratedStringUsesOnlyItsAlphabetAndRespectsItsMaximumLength() {
        assertThat(draw(Generators.strings("ab", 4), 5_000))
                .isNotEmpty()
                .allSatisfy(value -> assertThat(value).hasSizeLessThanOrEqualTo(4).matches("[ab]*"));
    }

    @Test
    void everyGeneratedByteArrayRespectsItsMaximumLength() {
        assertThat(draw(Generators.byteArrays(5), 5_000))
                .isNotEmpty()
                .allSatisfy(value -> assertThat(value).hasSizeLessThanOrEqualTo(5));
    }

    @Test
    void theWholeRangeOfLongProducesSmallMagnitudesAsWellAsLargeOnes() {
        final List<Long> drawn = draw(Generators.longs(Long.MIN_VALUE, Long.MAX_VALUE), 5_000);

        assertThat(drawn)
                .as("a uniform draw would make a one-byte encoding unreachable, and the property over "
                        + "it vacuous")
                .anySatisfy(value -> assertThat(value).isBetween(-127L, 127L));
        assertThat(drawn).anySatisfy(value -> assertThat(value).isGreaterThan(1L << 40));
    }

    @Test
    void anEmptyRangeIsRejectedRatherThanGeneratingNothing() {
        assertThatThrownBy(() -> Generators.integers(3, 2))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty range");
        assertThatThrownBy(() -> Generators.longs(3L, 2L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("empty range");
    }

    @Test
    void aLongRangeTooWideToRepresentIsRejectedUnlessItIsTheWholeOfLong() {
        assertThatThrownBy(() -> Generators.longs(Long.MIN_VALUE + 1, Long.MAX_VALUE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must be the whole of long");
        assertThat(Generators.longs(Long.MIN_VALUE, Long.MAX_VALUE)).isNotNull();
    }

    @Test
    void anEmptyAlphabetAndANegativeLengthAreRejected() {
        assertThatThrownBy(() -> Generators.strings("", 4))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("at least one character");
        assertThatThrownBy(() -> Generators.strings("ab", -1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot be negative");
        assertThatThrownBy(() -> Generators.byteArrays(-1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cannot be negative");
    }

    private static <T> List<T> draw(final Generator<T> generator, final int count) {
        final RandomGenerator random = new Random(A_FIXED_SEED);
        final List<T> drawn = new ArrayList<>(count);
        for (int index = 0; index < count; index++) {
            drawn.add(generator.generate(random));
        }
        return drawn;
    }
}
