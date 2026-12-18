package de.splatgames.aether.connex.api.properties;

import org.jetbrains.annotations.NotNull;

import java.util.List;
import java.util.random.RandomGenerator;

/**
 * A source of values for a property, together with the shrinker that makes a counterexample
 * readable.
 *
 * <p>The two halves belong to one type on purpose. A generator knows what its values are made of -
 * a range, an alphabet, a maximum length - and that is exactly the knowledge needed to produce a
 * simpler value that is still one this generator could have produced. Splitting them apart would
 * mean either a shrinker that guesses or a value type that carries its own provenance.
 *
 * <p>A counterexample that is reported unshrunk is a counterexample nobody reads: an eleven-byte
 * array of random bytes says nothing, and the single byte out of it that actually breaks the decoder
 * says everything.
 *
 * @param <T> the type of value produced
 */
public interface Generator<T> {

    /**
     * Produces one value from the given source of randomness.
     *
     * <p>The same source in the same state must produce the same value, because reproducing a
     * failure from its seed depends on nothing else.
     *
     * @param random the source of randomness, already seeded by the runner
     * @return the generated value
     */
    @NotNull
    T generate(@NotNull RandomGenerator random);

    /**
     * Returns values that are strictly simpler than the given one and that this generator could
     * itself have produced, ordered simplest first.
     *
     * <p>Ordered simplest first because the runner is greedy: it takes the first candidate that
     * still fails and shrinks again from there. A list that starts with the largest reduction
     * therefore converges in a handful of steps instead of walking down one element at a time.
     *
     * <p>"Strictly simpler" is what makes shrinking terminate. A candidate equal to the value it
     * came from, or one that could reproduce it later in the chain, is a loop; the runner carries a
     * step budget as a backstop but a generator is not entitled to rely on it.
     *
     * @param value the value to simplify
     * @return the candidates, possibly empty when the value is already as simple as this generator
     *         can make it
     */
    @NotNull
    List<T> shrink(@NotNull T value);
}
