package de.splatgames.aether.connex.api.diagnostic;

import de.splatgames.aether.connexus.example.ConnexusReportingFixture;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * Mistakes are collected and reported together, and the report is the thing a developer reads.
 */
class CollectedProblemsTest {

    @Test
    void aDefinitionWithSixMistakesReportsSixProblemsInOneException() {
        final CollectedProblems problems = new CollectedProblems();
        for (int mistake = 1; mistake <= 6; mistake++) {
            problems.report(new DiagnosticCode(4000 + mistake),
                    "Mistake number " + mistake + " is wrong.",
                    "Undo mistake number " + mistake + ".");
        }

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, problems::throwIfAny);

        assertThat(failure).isNotNull();
        assertThat(failure.problems())
                .extracting(Diagnostic::code)
                .containsExactly(new DiagnosticCode(4001), new DiagnosticCode(4002),
                        new DiagnosticCode(4003), new DiagnosticCode(4004),
                        new DiagnosticCode(4005), new DiagnosticCode(4006));
    }

    @Test
    void everyProblemOnTheExceptionCarriesALocationAndAnActionLineDistinctFromItsDescription() {
        final CollectedProblems problems = new CollectedProblems();
        for (int mistake = 1; mistake <= 6; mistake++) {
            problems.report(new DiagnosticCode(4000 + mistake),
                    "Mistake number " + mistake + " is wrong.",
                    "Undo mistake number " + mistake + ".");
        }

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, problems::throwIfAny);

        assertThat(failure).isNotNull();
        // This test class sits inside the framework's own packages, so the captured frame is not
        // its own line. That the frame is the caller's is proven from outside those packages, in
        // com.example.definition.CapturedSourceLocationTest.
        assertThat(failure.problems()).hasSize(6).allSatisfy(problem -> {
            assertThat(problem.location().getClassName()).isNotEqualTo(CollectedProblems.class.getName());
            assertThat(problem.location().getLineNumber()).isPositive();
            assertThat(problem.description()).isNotBlank();
            assertThat(problem.action()).isNotBlank().isNotEqualTo(problem.description());
        });
    }

    @Test
    void aCollectorWithNothingReportedThrowsNothing() {
        final CollectedProblems problems = new CollectedProblems();

        assertThatCode(problems::throwIfAny).doesNotThrowAnyException();
        assertThat(problems.isEmpty()).isTrue();
        assertThat(problems.size()).isZero();
        assertThat(problems.problems()).isEmpty();
    }

    @Test
    void theRenderedReportNumbersEveryProblemWithItsCodeItsLocationAndItsActionLine() {
        final CollectedProblems problems = new CollectedProblems();
        problems.report(new DiagnosticCode(4001), "Packet id 7 is registered twice in phase login.",
                "Give the second packet a different id.");
        problems.report(new DiagnosticCode(4002), "Packet Ping is registered with no codec.",
                "Pass a codec to register, or remove the registration.");

        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, problems::throwIfAny);

        assertThat(failure).isNotNull();
        final List<Diagnostic> reported = failure.problems();
        assertThat(failure.getMessage()).isEqualTo(
                "The protocol definition has 2 problems."
                        + "\n\n  1) AC4001 at " + reported.get(0).location()
                        + "\n     Packet id 7 is registered twice in phase login."
                        + "\n     Fix: Give the second packet a different id."
                        + "\n\n  2) AC4002 at " + reported.get(1).location()
                        + "\n     Packet Ping is registered with no codec."
                        + "\n     Fix: Pass a codec to register, or remove the registration.");
    }

    @Test
    void aSingleProblemIsCountedInTheSingular() {
        final CollectedProblems problems = new CollectedProblems();
        problems.report(new DiagnosticCode(4001), "Packet id 7 is registered twice.",
                "Give the second packet a different id.");

        assertThatThrownBy(problems::throwIfAny)
                .isInstanceOf(ProtocolDefinitionException.class)
                .hasMessageStartingWith("The protocol definition has 1 problem.");
    }

    @Test
    void theProblemsReadOffTheExceptionCannotBeModified() {
        final CollectedProblems problems = new CollectedProblems();
        problems.report(new DiagnosticCode(4001), "Packet id 7 is registered twice.",
                "Give the second packet a different id.");
        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, problems::throwIfAny);

        assertThat(failure).isNotNull();
        final List<Diagnostic> reported = failure.problems();
        assertThatThrownBy(reported::clear).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void aProblemReportedAfterTheExceptionWasRaisedDoesNotChangeIt() {
        final CollectedProblems problems = new CollectedProblems();
        problems.report(new DiagnosticCode(4001), "Packet id 7 is registered twice.",
                "Give the second packet a different id.");
        final ProtocolDefinitionException failure =
                catchThrowableOfType(ProtocolDefinitionException.class, problems::throwIfAny);

        problems.report(new DiagnosticCode(4002), "Packet Ping has no codec.",
                "Pass a codec to register.");

        assertThat(failure).isNotNull();
        assertThat(failure.problems()).hasSize(1);
        assertThat(problems.size()).isEqualTo(2);
    }

    @Test
    void aProblemReportedWithABlankActionLineIsRefused() {
        final CollectedProblems problems = new CollectedProblems();

        assertThatThrownBy(() -> problems.report(new DiagnosticCode(4001), "Something is wrong.", "  "))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("what to do instead");
        assertThat(problems.isEmpty()).isTrue();
    }

    @Test
    void aProblemReportedWithABlankDescriptionIsRefused() {
        final CollectedProblems problems = new CollectedProblems();

        assertThatThrownBy(() -> problems.report(new DiagnosticCode(4001), "", "Do something else."))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("what is wrong");
        assertThat(problems.isEmpty()).isTrue();
    }

    @Test
    void reportRefusesANullCode() {
        final CollectedProblems problems = new CollectedProblems();

        assertThatThrownBy(() -> problems.report(null, "Something is wrong.", "Do something else."))
                .isInstanceOf(NullPointerException.class);
        assertThat(problems.isEmpty()).isTrue();
    }

    @Test
    void reportRefusesANullDescription() {
        final CollectedProblems problems = new CollectedProblems();

        // The exact message Objects.requireNonNull(description, "description") produces, rather than
        // just the exception type, is what tells this apart from the NullPointerException isBlank()
        // would throw on its own if the explicit null check were ever deleted.
        assertThatThrownBy(() -> problems.report(new DiagnosticCode(4001), null, "Do something else."))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("description");
        assertThat(problems.isEmpty()).isTrue();
    }

    @Test
    void reportRefusesANullAction() {
        final CollectedProblems problems = new CollectedProblems();

        // Same reasoning as above: the exact message separates the explicit null check from the
        // NullPointerException isBlank() would throw anyway if the check were deleted.
        assertThatThrownBy(() -> problems.report(new DiagnosticCode(4001), "Something is wrong.", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("action");
        assertThat(problems.isEmpty()).isTrue();
    }

    @Test
    void aPackageThatOnlySharesATextualPrefixWithTheFrameworkIsNotMistakenForIt() {
        final CollectedProblems problems = new CollectedProblems();

        ConnexusReportingFixture.report(problems, new DiagnosticCode(4001), "Something is wrong.",
                "Do something else.");

        assertThat(problems.problems()).singleElement().satisfies(problem ->
                assertThat(problem.location().getClassName())
                        .isEqualTo(ConnexusReportingFixture.class.getName()));
    }

    @Test
    void whenEveryFrameOutsideTheFrameworkIsInsideTheJdkTheDeepestFrameworkFrameIsReported()
            throws InterruptedException {
        final CollectedProblems problems = new CollectedProblems();
        final ThreadEntryReportingFixture fixture = new ThreadEntryReportingFixture(
                problems, new DiagnosticCode(4001), "Something is wrong.", "Do something else.");

        final Thread thread = new Thread(fixture);
        thread.start();
        thread.join();

        assertThat(fixture.reported().location().getClassName())
                .isEqualTo(ThreadEntryReportingFixture.class.getName())
                .isNotEqualTo(Thread.class.getName());
    }
}
