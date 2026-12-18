package de.splatgames.aether.connex.api.diagnostic;

/**
 * Stands in for the framework methods that sit between a developer's mistake and the report of it.
 *
 * <p>It lives in the framework's own package on purpose: a location capture that skipped a fixed
 * number of frames would name a method in here instead of the line the developer wrote, and this
 * fixture is what makes that difference observable from a test.
 */
public final class FrameworkReportingFixture {

    private FrameworkReportingFixture() {
    }

    public static void reportThroughTwoFrameworkFrames(final CollectedProblems problems,
                                                       final DiagnosticCode code,
                                                       final String description,
                                                       final String action) {
        reportThroughOneMoreFrameworkFrame(problems, code, description, action);
    }

    private static void reportThroughOneMoreFrameworkFrame(final CollectedProblems problems,
                                                           final DiagnosticCode code,
                                                           final String description,
                                                           final String action) {
        problems.report(code, description, action);
    }
}
