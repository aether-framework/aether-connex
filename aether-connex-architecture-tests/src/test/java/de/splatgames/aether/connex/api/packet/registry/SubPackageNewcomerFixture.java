package de.splatgames.aether.connex.api.packet.registry;

/**
 * A deliberate violation of {@code apiPackagesDependInOneDirection}'s containment check: a class one
 * level under a declared layer rather than in it.
 *
 * <p>Defined with a trailing wildcard, the {@code packet} layer would absorb this class silently and
 * lend it its access rights, so a genuinely new fifth concern would arrive unreported. With the exact
 * package match the rule uses, it belongs to no layer and
 * {@code ensureAllClassesAreContainedInArchitectureIgnoring} reports it.
 */
public final class SubPackageNewcomerFixture {

    private SubPackageNewcomerFixture() {
    }

    public static void marker() {
        // Body left empty on purpose: the violation this fixture proves is about package
        // placement, not behavior.
    }
}
