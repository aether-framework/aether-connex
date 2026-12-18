package de.splatgames.aether.connex.api.properties;

import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.random.RandomGenerator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

/**
 * Proves the runner can fail.
 *
 * <p>A property runner that always passes is indistinguishable from a property runner that works,
 * right up to the day something is actually broken. Every test here therefore runs a claim that is
 * false on purpose and asserts what the runner did with it: that it reported the failure at all, that
 * the value it reported is the shrunk one rather than the one it stumbled on first, and that the seed
 * it printed brings the same failure back.
 */
class PropertyRunnerTest {

    private static final long A_FIXED_SEED = 20260101L;

    private static final int ENOUGH_TRIALS = 200;

    @Test
    void aDeliberatelyFalsePropertyIsReportedAsAFalsificationRatherThanPassing() {
        final Optional<Falsification<Integer>> falsification = PropertyRunner.falsify(
                Generators.integers(0, 1_000),
                value -> assertThat(value).isNegative(),
                A_FIXED_SEED,
                ENOUGH_TRIALS);

        assertThat(falsification).isPresent();
        assertThat(falsification.orElseThrow().failure()).isInstanceOf(AssertionError.class);
        assertThat(falsification.orElseThrow().failingTrial()).isEqualTo(1);
    }

    @Test
    void aPropertyThatHoldsForEveryGeneratedValueIsCheckedOncePerTrialAndReportsNothing() {
        final AtomicInteger checked = new AtomicInteger();

        final Optional<Falsification<Integer>> falsification = PropertyRunner.falsify(
                Generators.integers(0, 1_000),
                value -> {
                    checked.incrementAndGet();
                    assertThat(value).isBetween(0, 1_000);
                },
                A_FIXED_SEED,
                ENOUGH_TRIALS);

        assertThat(falsification).isEmpty();
        assertThat(checked).hasValue(ENOUGH_TRIALS);
    }

    @Test
    void theReportedValueIsTheSmallestOneThatStillFailsRatherThanTheFirstOneFound() {
        final Falsification<Integer> falsification = PropertyRunner.falsify(
                        Generators.integers(0, 1_000_000),
                        value -> assertThat(value).isLessThan(100),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.smallestFailingValue())
                .as("100 is the smallest value the property is false for")
                .isEqualTo(100);
        assertThat(falsification.firstFailingValue())
                .as("the value the run stumbled on first is not the one reported")
                .isGreaterThan(falsification.smallestFailingValue());
        assertThat(falsification.shrinkSteps()).isPositive();
    }

    @Test
    void theReportedSeedReproducesTheSameFailureOnASecondRun() {
        final Falsification<Integer> first = PropertyRunner.falsify(
                        Generators.integers(0, 1_000_000),
                        value -> assertThat(value).isLessThan(100),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        final Falsification<Integer> again = PropertyRunner.falsify(
                        Generators.integers(0, 1_000_000),
                        value -> assertThat(value).isLessThan(100),
                        first.seed(),
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(again.firstFailingValue()).isEqualTo(first.firstFailingValue());
        assertThat(again.smallestFailingValue()).isEqualTo(first.smallestFailingValue());
        assertThat(again.failingTrial()).isEqualTo(first.failingTrial());
    }

    @Test
    void aDifferentSeedExploresDifferentValuesRatherThanRepeatingTheSameRun() {
        final Falsification<Integer> fromOneSeed = PropertyRunner.falsify(
                        Generators.integers(0, 1_000_000),
                        value -> assertThat(value).isLessThan(100),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        final Falsification<Integer> fromAnother = PropertyRunner.falsify(
                        Generators.integers(0, 1_000_000),
                        value -> assertThat(value).isLessThan(100),
                        A_FIXED_SEED + 1L,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(fromAnother.firstFailingValue()).isNotEqualTo(fromOneSeed.firstFailingValue());
    }

    @Test
    void checkTurnsAFalsificationIntoAnAssertionErrorNamingTheShrunkValueAndTheSeedThatFoundIt() {
        final Throwable thrown = catchThrowable(() -> PropertyRunner.check(
                Generators.integers(0, 1_000_000),
                value -> assertThat(value).isLessThan(100)));

        // The seed is matched as a number rather than as DEFAULT_SEED, because this test must keep
        // meaning the same thing on an exploratory run started with the seed override.
        assertThat(thrown)
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("smallest failing value: 100")
                .hasMessageFindingMatch("-D" + PropertyRunner.SEED_PROPERTY.replace(".", "\\.") + "=-?\\d+");
        assertThat(thrown.getCause())
                .as("the original assertion is kept as the cause, not replaced by the report")
                .isInstanceOf(AssertionError.class);
    }

    @Test
    void checkReportsNothingWhenThePropertyHolds() {
        assertThat(catchThrowable(() -> PropertyRunner.check(
                Generators.integers(0, 1_000),
                value -> assertThat(value).isBetween(0, 1_000))))
                .isNull();
    }

    @Test
    void aPropertyThatThrowsSomethingOtherThanAnAssertionErrorIsAFalsificationToo() {
        final Falsification<Integer> falsification = PropertyRunner.falsify(
                        Generators.integers(0, 1_000),
                        value -> {
                            throw new IllegalStateException("a decoder that lost its footing");
                        },
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.failure())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("a decoder that lost its footing");
    }

    @Test
    void shrinkingStopsAtItsBudgetRatherThanLoopingOnAGeneratorThatNeverSimplifies() {
        final AtomicInteger shrinkCalls = new AtomicInteger();
        final Generator<Integer> neverSimplifies = new Generator<>() {

            @Override
            public @NotNull Integer generate(final @NotNull RandomGenerator random) {
                return 7;
            }

            @Override
            public @NotNull List<Integer> shrink(final @NotNull Integer value) {
                shrinkCalls.incrementAndGet();
                return List.of(value);
            }
        };

        final Falsification<Integer> falsification = PropertyRunner.falsify(
                        neverSimplifies,
                        value -> assertThat(value).isNegative(),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.smallestFailingValue()).isEqualTo(7);
        assertThat(shrinkCalls.get())
                .as("a shrinker that returns the value it was given must not hang the run")
                .isLessThan(10_000);
    }

    @Test
    void aRunOfNoTrialsIsRejectedBecauseItWouldProveNothing() {
        assertThatThrownBy(() -> PropertyRunner.falsify(
                Generators.integers(0, 1_000),
                value -> assertThat(value).isNotNull(),
                A_FIXED_SEED,
                0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("proves nothing");
    }

    @Test
    void theReportNamesBothValuesTheStepCountAndTheFailure() {
        final Falsification<byte[]> falsification = PropertyRunner.falsify(
                        Generators.byteArrays(8),
                        value -> assertThat(value).isEmpty(),
                        A_FIXED_SEED,
                        ENOUGH_TRIALS)
                .orElseThrow();

        assertThat(falsification.describe())
                .contains("Property falsified on trial")
                .contains("smallest failing value: [")
                .contains("first failing value:    [")
                .contains("shrunk in")
                .contains("reproduce with -D" + PropertyRunner.SEED_PROPERTY + "=" + A_FIXED_SEED);
    }
}
