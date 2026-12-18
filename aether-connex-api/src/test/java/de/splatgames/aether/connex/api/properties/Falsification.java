package de.splatgames.aether.connex.api.properties;

import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.Objects;

/**
 * What a run has to say when a property did not hold: the smallest value that still fails, the value
 * it was shrunk from, and the seed that produced it.
 *
 * <p>The seed is here rather than only in the log line because it is the whole of what a reader needs
 * to see the same failure again on their own machine. A counterexample without a seed is an anecdote.
 *
 * @param seed                 the seed the failing run was started from
 * @param trials               the number of trials the run was configured for
 * @param failingTrial         the one-based index of the trial that first failed
 * @param firstFailingValue    the value that trial generated, before any shrinking
 * @param smallestFailingValue the simplest value found that still fails
 * @param shrinkSteps          how many successful simplifications separate the two values
 * @param failure              what the property threw for the smallest failing value
 * @param <T>                  the type of value the property was checked over
 */
public record Falsification<T>(long seed,
                               int trials,
                               int failingTrial,
                               @NotNull T firstFailingValue,
                               @NotNull T smallestFailingValue,
                               int shrinkSteps,
                               @NotNull Throwable failure) {

    /**
     * Rejects a falsification that is missing any of the three things a reader needs.
     */
    public Falsification {
        Objects.requireNonNull(firstFailingValue, "firstFailingValue");
        Objects.requireNonNull(smallestFailingValue, "smallestFailingValue");
        Objects.requireNonNull(failure, "failure");
    }

    /**
     * Returns the report, as several lines, naming the smallest failing value and how to reproduce
     * the run that found it.
     *
     * @return the report
     */
    @NotNull
    public String describe() {
        return "Property falsified on trial " + this.failingTrial + " of " + this.trials + "."
                + System.lineSeparator()
                + "  smallest failing value: " + render(this.smallestFailingValue)
                + System.lineSeparator()
                + "  first failing value:    " + render(this.firstFailingValue)
                + System.lineSeparator()
                + "  shrunk in " + this.shrinkSteps + " step(s)"
                + System.lineSeparator()
                + "  failure: " + this.failure
                + System.lineSeparator()
                + "  reproduce with -D" + PropertyRunner.SEED_PROPERTY + "=" + this.seed;
    }

    /**
     * Renders a value so that the report shows what the value actually is rather than where it lives:
     * an array prints its contents, and a string prints its quotes so that a trailing space is
     * visible.
     *
     * @param value the value to render
     * @return the rendering
     */
    private static @NotNull String render(final @NotNull Object value) {
        if (value instanceof byte[] bytes) {
            return Arrays.toString(bytes);
        }
        if (value instanceof String text) {
            return "\"" + text + "\"";
        }
        return String.valueOf(value);
    }
}
