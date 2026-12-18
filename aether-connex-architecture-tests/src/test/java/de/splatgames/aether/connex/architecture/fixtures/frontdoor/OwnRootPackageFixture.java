package de.splatgames.aether.connex.architecture.fixtures.frontdoor;

import de.splatgames.aether.connex.architecture.fixtures.frontdoor.internal.FrontDoorInternalFixture;

// The shape the narrowing exists for: a class in a module's root package reaching the internals of
// the module it belongs to. Compiled into the same pretend module as the internal package it
// reaches, which is what the fixture test arranges by copying the two packages into one directory.
public final class OwnRootPackageFixture {

    private OwnRootPackageFixture() {
    }

    public static int reach() {
        return FrontDoorInternalFixture.marker();
    }
}
