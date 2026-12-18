package de.splatgames.aether.connex.api.properties;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;
import java.util.Random;
import java.util.random.RandomGenerator;

/**
 * Runs a property over generated values and, when one of them falsifies it, shrinks that value and
 * reports the smallest one that still fails together with the seed that produced it.
 *
 * <h2>The seed is fixed by default, and what that costs</h2>
 *
 * <p>Every run starts from {@link #DEFAULT_SEED} unless told otherwise, so a property that fails on
 * a build machine fails identically on a desk, and a property that passes today passes tomorrow for
 * the same reason rather than by luck. The price is exactly as large as the benefit: a fixed seed
 * runs the same cases every time and therefore stops finding new ones the moment it has run once.
 * These properties are a regression net, not a search.
 *
 * <p>The search is available and is meant to be used deliberately: {@code -D} the system property
 * named by {@link #SEED_PROPERTY} to a number to run a different fixed set, or to
 * {@link #RANDOM_SEED} to draw a fresh seed per run, and {@link #TRIALS_PROPERTY} to run more of
 * them. A failure found that way reports the seed it drew, which turns the finding back into a fixed
 * case that can be pinned in the source.
 *
 * <h2>Why this stays in test sources</h2>
 *
 * <p>The four codec properties a user holds their own codecs to are published from
 * {@code aether-connex-testkit}. This runner stays in test sources until there is a caller outside
 * this repository to name.
 */
public final class PropertyRunner {

    /**
     * The system property that overrides the seed: a decimal {@code long}, or {@link #RANDOM_SEED}
     * for a fresh one per run.
     */
    public static final String SEED_PROPERTY = "aether.connex.properties.seed";

    /**
     * The system property that overrides the number of trials per property.
     */
    public static final String TRIALS_PROPERTY = "aether.connex.properties.trials";

    /**
     * The value of {@link #SEED_PROPERTY} that asks for a fresh seed on every run.
     */
    public static final String RANDOM_SEED = "random";

    /**
     * The seed every run starts from unless overridden. An arbitrary constant: its only property is
     * that it does not change between runs.
     */
    public static final long DEFAULT_SEED = 20260101L;

    /**
     * The number of values a property is checked over unless overridden.
     */
    public static final int DEFAULT_TRIALS = 1000;

    /**
     * The most successful simplifications a single falsification may take before the report is
     * written anyway.
     *
     * <p>A backstop rather than a policy. A generator whose shrinker returns a candidate that is not
     * strictly simpler would otherwise turn a failed test into a hang, and a hang inside a test that
     * was already failing is the worst of both.
     */
    private static final int MAX_SHRINK_STEPS = 500;

    private PropertyRunner() {
    }

    /**
     * Checks the property over generated values and fails the calling test when one of them
     * falsifies it.
     *
     * <p>The seed and the number of trials come from the system properties documented on this class,
     * so an exploratory run needs no change to the test.
     *
     * @param generator the source of values
     * @param property  the claim that is supposed to hold for all of them
     * @param <T>       the type of value
     * @throws AssertionError if a generated value falsifies the property, carrying the smallest such
     *                        value, the seed and the original failure as its cause
     */
    public static <T> void check(final @NotNull Generator<T> generator, final @NotNull Property<T> property) {
        final Optional<Falsification<T>> falsification =
                falsify(generator, property, configuredSeed(), configuredTrials());
        if (falsification.isPresent()) {
            throw new AssertionError(falsification.get().describe(), falsification.get().failure());
        }
    }

    /**
     * Runs the property over the given number of generated values from the given seed and returns the
     * falsification, if there was one, instead of throwing it.
     *
     * <p>This is what {@link #check} is built from, and it is public for the two callers that need
     * the outcome as a value rather than as a failure: the harness's own tests, which have to prove
     * that a false property really is reported and really is shrunk, and an exploratory run that
     * wants to inspect a counterexample rather than stop at it.
     *
     * @param generator the source of values
     * @param property  the claim that is supposed to hold for all of them
     * @param seed      the seed the run starts from
     * @param trials    how many values to check, at least one
     * @param <T>       the type of value
     * @return the falsification, or empty when the property held for every generated value
     * @throws IllegalArgumentException if the number of trials is not positive
     */
    @NotNull
    public static <T> Optional<Falsification<T>> falsify(final @NotNull Generator<T> generator,
                                                         final @NotNull Property<T> property,
                                                         final long seed,
                                                         final int trials) {
        if (trials < 1) {
            throw new IllegalArgumentException("a property checked over " + trials + " values proves nothing");
        }
        final RandomGenerator random = new Random(seed);
        for (int trial = 1; trial <= trials; trial++) {
            final T value = generator.generate(random);
            final Throwable failure = failureOf(property, value);
            if (failure != null) {
                return Optional.of(shrink(generator, property, seed, trials, trial, value, failure));
            }
        }
        return Optional.empty();
    }

    /**
     * Walks from the value that failed to the simplest one this generator can reach that still fails,
     * greedily: the first candidate that fails becomes the new starting point.
     *
     * @param generator    the source the candidates come from
     * @param property     the claim being falsified
     * @param seed         the seed of the run, carried into the report
     * @param trials       the configured number of trials, carried into the report
     * @param failingTrial the trial that failed
     * @param value        the value it generated
     * @param failure      what the property threw for that value
     * @param <T>          the type of value
     * @return the report
     */
    private static <T> @NotNull Falsification<T> shrink(final @NotNull Generator<T> generator,
                                                        final @NotNull Property<T> property,
                                                        final long seed,
                                                        final int trials,
                                                        final int failingTrial,
                                                        final @NotNull T value,
                                                        final @NotNull Throwable failure) {
        T smallest = value;
        Throwable smallestFailure = failure;
        int steps = 0;
        boolean simplified = true;
        while (simplified && steps < MAX_SHRINK_STEPS) {
            simplified = false;
            for (final T candidate : generator.shrink(smallest)) {
                final Throwable candidateFailure = failureOf(property, candidate);
                if (candidateFailure != null) {
                    smallest = candidate;
                    smallestFailure = candidateFailure;
                    steps++;
                    simplified = true;
                    break;
                }
            }
        }
        return new Falsification<>(seed, trials, failingTrial, value, smallest, steps, smallestFailure);
    }

    /**
     * Returns what the property threw for the value, or {@code null} when it held.
     *
     * @param property the claim to check
     * @param value    the value to check it for
     * @param <T>      the type of value
     * @return the throwable, or {@code null} when the property held
     */
    private static <T> @Nullable Throwable failureOf(final @NotNull Property<T> property, final @NotNull T value) {
        try {
            property.check(value);
            return null;
        } catch (final Throwable thrown) {
            return thrown;
        }
    }

    private static long configuredSeed() {
        final String configured = System.getProperty(SEED_PROPERTY);
        if (configured == null) {
            return DEFAULT_SEED;
        }
        if (RANDOM_SEED.equals(configured)) {
            return RandomGenerator.getDefault().nextLong();
        }
        try {
            return Long.parseLong(configured.trim());
        } catch (final NumberFormatException notANumber) {
            throw new IllegalArgumentException(
                    SEED_PROPERTY + " must be a decimal long or \"" + RANDOM_SEED + "\", not \"" + configured + "\"",
                    notANumber);
        }
    }

    private static int configuredTrials() {
        final String configured = System.getProperty(TRIALS_PROPERTY);
        if (configured == null) {
            return DEFAULT_TRIALS;
        }
        try {
            return Integer.parseInt(configured.trim());
        } catch (final NumberFormatException notANumber) {
            throw new IllegalArgumentException(
                    TRIALS_PROPERTY + " must be a decimal int, not \"" + configured + "\"", notANumber);
        }
    }
}
