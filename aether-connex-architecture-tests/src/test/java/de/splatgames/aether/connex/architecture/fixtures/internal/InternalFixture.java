package de.splatgames.aether.connex.architecture.fixtures.internal;

/**
 * A type in a package matching {@code ..internal..}, used only to prove that
 * {@code internalsAreNotReachedFromOutside} is evergreen: it fires for any {@code internal}
 * package, not only {@code core.internal}.
 *
 * @see de.splatgames.aether.connex.architecture.fixtures.outside.ReachesInternalFixture
 */
public final class InternalFixture {

    private InternalFixture() {
    }

    public static int marker() {
        return 1;
    }
}
