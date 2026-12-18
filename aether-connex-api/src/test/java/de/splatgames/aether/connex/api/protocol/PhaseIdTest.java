package de.splatgames.aether.connex.api.protocol;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * A phase identity is its name: two of them are equal when the names are, and they sort by name.
 */
class PhaseIdTest {

    @Test
    void anEmptyPhaseNameIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of(""))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("must not be empty");
    }

    @Test
    void aPhaseNameContainingWhitespaceIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login phase"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whitespace")
                .hasMessageContaining("index 5");
    }

    @Test
    void aPhaseNameContainingALineBreakIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login\nplay"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("control characters");
    }

    @Test
    void aPhaseNameContainingANoBreakSpaceIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login\u00A0phase"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whitespace");
    }

    @Test
    void aPhaseNameContainingAFigureSpaceIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login\u2007phase"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whitespace");
    }

    @Test
    void aPhaseNameContainingANarrowNoBreakSpaceIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login\u202Fphase"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("whitespace");
    }

    @Test
    void aPhaseNameContainingAZeroWidthSpaceIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login\u200Bphase"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("format character");
    }

    @Test
    void aPhaseNameContainingAByteOrderMarkIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login\uFEFFphase"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("format character");
    }

    @Test
    void aPhaseNameContainingARightToLeftOverrideIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login\u202Ephase"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("format character");
    }

    @Test
    void aPhaseNameContainingAnUnpairedSurrogateIsRefusedWithAnIllegalArgumentException() {
        assertThatThrownBy(() -> PhaseId.of("login\uD800phase"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("unpaired surrogate");
    }

    @Test
    void aPhaseNameContainingAValidSurrogatePairIsAccepted() {
        assertThat(PhaseId.of("login\uD83D\uDE00phase").name()).isEqualTo("login\uD83D\uDE00phase");
    }

    @Test
    void aNullPhaseNameIsRefusedWithANullPointerException() {
        assertThatThrownBy(() -> PhaseId.of(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessageContaining("name");
    }

    @Test
    void twoIdentitiesCreatedIndependentlyForTheSamePhaseAreEqual() {
        assertThat(PhaseId.of("login"))
                .isEqualTo(PhaseId.of("login"))
                .hasSameHashCodeAs(PhaseId.of("login"))
                .isNotEqualTo(PhaseId.of("play"));
    }

    @Test
    void anIdentityIsNotEqualToItsOwnName() {
        assertThat(PhaseId.of("login")).isNotEqualTo("login");
    }

    @Test
    void theNaturalOrderIsTheNamesOrderAndIsConsistentWithEquals() {
        assertThat(PhaseId.of("login")).isLessThan(PhaseId.of("play"));
        assertThat(PhaseId.of("play")).isGreaterThan(PhaseId.of("handshake"));
        assertThat(PhaseId.of("login")).isEqualByComparingTo(PhaseId.of("login"));
    }

    @Test
    void aReportListsTheSamePhasesInTheSameOrderTwice() {
        final List<PhaseId> onePass = new ArrayList<>(
                List.of(PhaseId.of("play"), PhaseId.of("handshake"), PhaseId.of("login")));
        final List<PhaseId> anotherPass = new ArrayList<>(
                List.of(PhaseId.of("login"), PhaseId.of("play"), PhaseId.of("handshake")));

        onePass.sort(Comparator.naturalOrder());
        anotherPass.sort(Comparator.naturalOrder());

        assertThat(onePass).containsExactlyElementsOf(anotherPass);
        assertThat(onePass).extracting(PhaseId::name).containsExactly("handshake", "login", "play");
    }

    @Test
    void aPhaseReadsAsItsNameWhenInterpolatedIntoAMessage() {
        assertThat("in phase " + PhaseId.of("login") + ".").isEqualTo("in phase login.");
        assertThat(PhaseId.of("login").name()).isEqualTo("login");
    }
}
