/**
 * A small property-testing harness: a generator, a shrinker per generator, and a runner that
 * reports the smallest failing value together with the seed that produced it.
 *
 * <h2>Why this exists rather than a library</h2>
 *
 * <p>Round trip and canonicity are properties over every value a codec can carry, not over the
 * three examples somebody thought of, so this project needs property-based tests. It does not need
 * a property-based testing framework: what is used here is a generator, a shrinker and a loop.
 * The maintained options on Maven Central were weighed and none fit - the ones with integrated
 * shrinking are unmaintained or still on JUnit 4, and the one that is alive has no shrinking at all
 * and pulls a whole functional-programming core in behind it.
 *
 * <h2>What it deliberately does not have</h2>
 *
 * <p>No annotations, no parameter injection, no arbitrary providers found by reflection, no
 * failure database, no statistics, no edge-case catalog. A property here is a call to
 * {@link de.splatgames.aether.connex.api.properties.PropertyRunner#check} from an ordinary
 * {@code @Test} method, which means a failure is an ordinary test failure and needs no separate
 * engine on the test classpath to be understood.
 *
 * <h2>Why this stays in test sources</h2>
 *
 * <p>The four codec properties are published from {@code aether-connex-testkit} so that a user's
 * codecs can be held to the same standard as the framework's own. This package is intentionally left
 * here: a type moved into a published module before anyone outside can name a use for it is a public
 * surface acquired by accident. Nothing here is API, and nothing here is published.
 */
package de.splatgames.aether.connex.api.properties;
