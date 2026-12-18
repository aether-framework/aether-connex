package de.splatgames.aether.connex.api.diagnostic;

import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A code is a value over a four-digit number, and anything else is refused.
 */
class DiagnosticCodeTest {

    @Test
    void aNumberBeyondFourDigitsIsRefused() {
        assertThatThrownBy(() -> new DiagnosticCode(10_000))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("four-digit")
                .hasMessageContaining("10000");
    }

    @Test
    void aNegativeNumberIsRefused() {
        assertThatThrownBy(() -> new DiagnosticCode(-1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("-1");
    }

    @Test
    void theEndsOfTheRangeAreAccepted() {
        assertThat(new DiagnosticCode(0).id()).isEqualTo("AC0000");
        assertThat(new DiagnosticCode(9999).id()).isEqualTo("AC9999");
    }

    @Test
    void aCodeRendersWithItsPrefixAndFourDigits() {
        assertThat(new DiagnosticCode(7).id()).isEqualTo("AC0007");
        assertThat(new DiagnosticCode(1001).id()).isEqualTo("AC1001");
    }

    @Test
    void aCodeInterpolatedIntoAMessageReadsAsTheCodeItIsSearchedFor() {
        assertThat("Reported " + new DiagnosticCode(1001) + ".").isEqualTo("Reported AC1001.");
    }

    @Test
    void twoCodesWithTheSameNumberAreEqualAndHashAlike() {
        assertThat(new DiagnosticCode(1001))
                .isEqualTo(new DiagnosticCode(1001))
                .hasSameHashCodeAs(new DiagnosticCode(1001))
                .isNotEqualTo(new DiagnosticCode(1002));
    }

    @Test
    void aTestCanInventACodeWithoutSpendingOneFromTheCatalog() {
        assertThat(new DiagnosticCode(4242).number()).isEqualTo(4242);
    }

    @Test
    void theRenderedIdIsTheAsciiFormRegardlessOfTheDefaultLocale() {
        final Locale original = Locale.getDefault();
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"));
            assertThat(new DiagnosticCode(1001).id()).isEqualTo("AC1001");
            assertThat(new DiagnosticCode(1001).toString()).isEqualTo("AC1001");
        } finally {
            Locale.setDefault(original);
        }
    }
}
