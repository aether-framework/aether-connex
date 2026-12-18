package de.splatgames.aether.connex.api.properties;

import org.jetbrains.annotations.NotNull;

/**
 * A claim that is supposed to hold for every value a generator can produce.
 *
 * <p>It is written as a check that throws rather than as a predicate that returns {@code false},
 * so that the ordinary assertion library carries the report. A predicate can say that the property
 * did not hold; an assertion says what was expected, what was found and on which line, and that
 * difference is the whole of what a reader gets on a failure.
 *
 * <p>Any {@link java.lang.Throwable} counts as a falsification, not only an {@link AssertionError}.
 * A codec that answers malformed input with an {@link IndexOutOfBoundsException} has falsified the
 * property that malformed input is answered with a declared violation, and a runner that let that
 * escape as an error would report it against the unshrunk value.
 *
 * @param <T> the type of value checked
 */
@FunctionalInterface
public interface Property<T> {

    /**
     * Checks the claim for one value, throwing when it does not hold.
     *
     * @param value the value to check
     */
    void check(@NotNull T value);
}
