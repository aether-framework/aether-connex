package de.splatgames.aether.connex.api.diagnostic;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A diagnostic says what is wrong and what to do about it, and refuses to say neither.
 */
class DiagnosticTest {

    private static final StackTraceElement SOMEWHERE =
            new StackTraceElement("com.example.Chat", "define", "Chat.java", 24);

    @Test
    void aBlankDescriptionIsRefused() {
        assertThatThrownBy(() -> new Diagnostic(new DiagnosticCode(4001), "   ", "Do this.", SOMEWHERE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("what is wrong");
    }

    @Test
    void aBlankActionIsRefused() {
        assertThatThrownBy(() -> new Diagnostic(new DiagnosticCode(4001), "This is wrong.", "", SOMEWHERE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("what to do instead");
    }

    @Test
    void aMissingLocationIsRefused() {
        assertThatThrownBy(() -> new Diagnostic(new DiagnosticCode(4001), "This is wrong.", "Do this.", null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("location");
    }

    @Test
    void aDiagnosticReadsAsOneLineNamingItsCodeLocationDescriptionAndAction() {
        final Diagnostic problem =
                new Diagnostic(new DiagnosticCode(4001), "Packet id 7 is registered twice.",
                        "Give the second packet a different id.", SOMEWHERE);

        assertThat(problem).hasToString("AC4001 at com.example.Chat.define(Chat.java:24): "
                + "Packet id 7 is registered twice. Fix: Give the second packet a different id.");
    }

    @Test
    void theDescriptionAndTheActionAreReadableSeparately() {
        final Diagnostic problem =
                new Diagnostic(new DiagnosticCode(4001), "Packet id 7 is registered twice.",
                        "Give the second packet a different id.", SOMEWHERE);

        assertThat(problem.description()).isEqualTo("Packet id 7 is registered twice.");
        assertThat(problem.action()).isEqualTo("Give the second packet a different id.");
        assertThat(problem.code()).isEqualTo(new DiagnosticCode(4001));
        assertThat(problem.location()).isEqualTo(SOMEWHERE);
    }
}
