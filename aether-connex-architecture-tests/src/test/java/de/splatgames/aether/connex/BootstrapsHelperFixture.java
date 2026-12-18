package de.splatgames.aether.connex;

import de.splatgames.aether.connex.architecture.fixtures.internal.InternalFixture;

// The shape theFacadeReachesNothingInternal exists to catch now that it is scoped by package rather
// than by name: a helper sitting beside the facade in its own bare root package, under a name an
// earlier, name-based version of the rule never matched, reaching into an internal package directly
// instead of going through the module's one designated engine-assembler. Read only through the copy
// ModuleBoundaryFixtureTest's moduleHolding makes in a directory of its own, so it is never evaluated
// alongside the real de.splatgames.aether.connex classes aether-connex-core publishes.
public final class BootstrapsHelperFixture {

    private BootstrapsHelperFixture() {
    }

    public static int reach() {
        return InternalFixture.marker();
    }
}
