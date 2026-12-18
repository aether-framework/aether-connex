package de.splatgames.aether.connex.architecture.fixtures.outside;

import de.splatgames.aether.connex.architecture.fixtures.internal.InternalFixture;

/**
 * A deliberate violation of {@code internalsAreNotReachedFromOutside}: a class outside any
 * {@code internal} package reaching into one anyway.
 *
 * @see de.splatgames.aether.connex.architecture.fixtures.internal.InternalFixture
 */
public final class ReachesInternalFixture {

    private ReachesInternalFixture() {
    }

    public static int reach() {
        return InternalFixture.marker();
    }
}
