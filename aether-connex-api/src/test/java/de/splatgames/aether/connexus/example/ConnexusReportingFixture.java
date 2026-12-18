package de.splatgames.aether.connexus.example;

import de.splatgames.aether.connex.api.diagnostic.CollectedProblems;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;

/**
 * Stands in for application code whose package happens to start with the same letters as the
 * framework's own package, without being the framework.
 *
 * <p>{@code de.splatgames.aether.connexus} is not {@code de.splatgames.aether.connex}: the two
 * share a textual prefix but not a package. A boundary check that uses plain
 * {@link String#startsWith(String)} without a package-separator boundary mistakes this class for a
 * framework frame and skips over it when it is, in fact, exactly the caller a location capture is
 * supposed to name.
 */
public final class ConnexusReportingFixture {

    private ConnexusReportingFixture() {
    }

    public static void report(final CollectedProblems problems,
                              final DiagnosticCode code,
                              final String description,
                              final String action) {
        problems.report(code, description, action);
    }
}
