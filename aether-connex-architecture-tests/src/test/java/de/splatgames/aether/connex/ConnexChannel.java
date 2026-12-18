package de.splatgames.aether.connex;

import de.splatgames.aether.connex.architecture.fixtures.internal.InternalFixture;

// A fixture standing in for the one class theFacadeReachesNothingInternal exempts by the name
// ConnexChannel. Compiled only into this module's own test classes and read only through the copy
// ModuleBoundaryFixtureTest's moduleHolding makes in a directory of its own, so it never sits beside
// the real de.splatgames.aether.connex.ConnexChannel that aether-connex-core publishes.
public final class ConnexChannel {

    private ConnexChannel() {
    }

    public static int reach() {
        return InternalFixture.marker();
    }
}
