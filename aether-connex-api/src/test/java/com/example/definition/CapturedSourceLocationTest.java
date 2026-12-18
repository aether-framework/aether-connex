package com.example.definition;

import de.splatgames.aether.connex.api.diagnostic.CollectedProblems;
import de.splatgames.aether.connex.api.diagnostic.Diagnostic;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.FrameworkReportingFixture;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * The location on a collected problem names the caller's own line.
 *
 * <p>This test deliberately sits outside {@code de.splatgames.aether.connex}. A test inside those
 * packages cannot tell a correct capture from one that names the first framework method it finds,
 * because both would be inside the framework. From here, the two answers differ.
 *
 * <p>Line numbers are never written down as literals: each test records its own line and then
 * reports on the very next one, so moving the file cannot make the test lie.
 */
class CapturedSourceLocationTest {

    private static final DiagnosticCode CODE = new DiagnosticCode(4242);

    @Test
    void aReportedProblemNamesTheLineOfTheCallerThatMadeTheMistake() {
        final CollectedProblems problems = new CollectedProblems();

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        problems.report(CODE, "A packet id is registered twice.", "Give one of them a different id.");

        final Diagnostic problem = problems.problems().getFirst();
        assertThat(problem.location().getClassName()).isEqualTo(CapturedSourceLocationTest.class.getName());
        assertThat(problem.location().getMethodName())
                .isEqualTo("aReportedProblemNamesTheLineOfTheCallerThatMadeTheMistake");
        assertThat(problem.location().getFileName()).isEqualTo("CapturedSourceLocationTest.java");
        assertThat(problem.location().getLineNumber()).isEqualTo(here.getLineNumber() + 1);
    }

    @Test
    void aProblemReportedThroughSeveralFrameworkFramesStillNamesTheCallersLine() {
        final CollectedProblems problems = new CollectedProblems();

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        FrameworkReportingFixture.reportThroughTwoFrameworkFrames(problems, CODE, "Wrong.", "Do this.");

        final Diagnostic problem = problems.problems().getFirst();
        assertThat(problem.location().getClassName()).isEqualTo(CapturedSourceLocationTest.class.getName());
        assertThat(problem.location().getLineNumber()).isEqualTo(here.getLineNumber() + 1);
    }

    @Test
    void theCapturedLocationIsNeverAFrameInsideTheFramework() {
        final CollectedProblems problems = new CollectedProblems();
        FrameworkReportingFixture.reportThroughTwoFrameworkFrames(problems, CODE, "Wrong.", "Do this.");

        assertThat(problems.problems().getFirst().location().getClassName())
                .doesNotStartWith("de.splatgames.aether.connex");
    }

    @Test
    void theLocationSurvivesOntoTheThrownException() {
        final CollectedProblems problems = new CollectedProblems();

        final StackTraceElement here = new Throwable().getStackTrace()[0];
        problems.report(CODE, "A packet id is registered twice.", "Give one of them a different id.");

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, problems::throwIfAny);

        assertThat(failure).isNotNull();
        assertThat(failure.problems().getFirst().location().getLineNumber())
                .isEqualTo(here.getLineNumber() + 1);
        assertThat(failure.getMessage())
                .contains("CapturedSourceLocationTest.java:" + (here.getLineNumber() + 1));
    }
}
