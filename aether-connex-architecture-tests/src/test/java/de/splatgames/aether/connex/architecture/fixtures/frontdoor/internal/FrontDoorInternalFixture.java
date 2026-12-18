package de.splatgames.aether.connex.architecture.fixtures.frontdoor.internal;

// The internals of the pretend module whose root package is
// de.splatgames.aether.connex.architecture.fixtures.frontdoor. Reached by that module's own front
// door, which the narrowed rule permits, and by a neighboring module's front door, which it does
// not.
public final class FrontDoorInternalFixture {

    private FrontDoorInternalFixture() {
    }

    public static int marker() {
        return 1;
    }
}
