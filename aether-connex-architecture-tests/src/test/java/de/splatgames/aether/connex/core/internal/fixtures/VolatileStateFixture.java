package de.splatgames.aether.connex.core.internal.fixtures;

// A deliberate violation of theLookupPathHoldsNoVolatileField, compiled under the package the rule
// scopes so that LookupPathFixtureTest can prove the rule still fires without the frozen table
// having to hold a field it must never hold. ImportOption.DoNotIncludeTests keeps it out of the
// rule's own import.
public final class VolatileStateFixture {

    private volatile int generation;

    public int nextGeneration() {
        return ++this.generation;
    }
}
