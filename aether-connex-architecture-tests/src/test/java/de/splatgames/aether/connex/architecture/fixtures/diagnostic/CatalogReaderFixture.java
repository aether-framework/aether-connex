package de.splatgames.aether.connex.architecture.fixtures.diagnostic;

import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;

// The other half of SelfReadCatalogFixture: a class outside the catalog that reads one of its
// codes. Without it, a rule that reported every field of the fixture would pass the self-read tests
// as convincingly as the rule that actually excludes only a self-read.
public final class CatalogReaderFixture {

    private CatalogReaderFixture() {
    }

    public static DiagnosticCode readTheCatalog() {
        return SelfReadCatalogFixture.READ_BY_ANOTHER_CLASS;
    }
}
