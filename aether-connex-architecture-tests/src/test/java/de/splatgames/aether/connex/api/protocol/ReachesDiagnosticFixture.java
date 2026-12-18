package de.splatgames.aether.connex.api.protocol;

import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;

/**
 * A deliberate violation of {@code apiPackagesDependInOneDirection}: a class in {@code protocol},
 * the package that may access none of the others, reaching into {@code diagnostic}.
 *
 * <p>Declared in the layer's own package rather than in a nested {@code fixtures} one. A class
 * one level under a declared layer belongs to no layer at all, so the only violation it can
 * produce is the containment one - which {@code SubPackageNewcomerFixture} already covers and
 * which says nothing about whether {@code protocol} is allowed to reach {@code diagnostic}. This
 * fixture once sat there, and for that whole time the clause it was written to
 * defend could be deleted with the test still green.
 *
 * <p>Compiled here rather than in the real module so that {@code PackageBoundaryFixtureTest} can
 * prove the rule still fires without giving {@code aether-connex-api} a reason to draw that arrow.
 * {@code ImportOption.DoNotIncludeTests} keeps it out of the rule's own import.
 */
public final class ReachesDiagnosticFixture {

    private ReachesDiagnosticFixture() {
    }

    public static DiagnosticCode reachUpwards() {
        return Diagnostics.LENGTH_EXCEEDS_LIMIT;
    }
}
