package de.splatgames.aether.connex.architecture.fixtures.neighbor;

import de.splatgames.aether.connex.architecture.fixtures.frontdoor.internal.FrontDoorInternalFixture;

// The hole a wider narrowing would open: a class that sits in its own module's root package and
// reaches into a different module's internals anyway. It is copied into a pretend module of its
// own, so nothing but the location the two classes were loaded from tells this shape apart from
// OwnRootPackageFixture's.
public final class NeighborRootPackageFixture {

    private NeighborRootPackageFixture() {
    }

    public static int reach() {
        return FrontDoorInternalFixture.marker();
    }
}
