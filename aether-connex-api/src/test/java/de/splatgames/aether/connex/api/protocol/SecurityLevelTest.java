package de.splatgames.aether.connex.api.protocol;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SecurityLevelTest {

    @Test
    void aPlaintextChannelDoesNotSatisfyAPhaseThatRequiresAnEncryptedOne() {
        assertThat(SecurityLevel.PLAINTEXT.isAtLeast(SecurityLevel.ENCRYPTED))
                .as("this is the direction that makes a transition a downgrade, and the negative "
                        + "answer is the whole of what AC1018 rests on")
                .isFalse();
    }

    @Test
    void anEncryptedChannelSatisfiesAPhaseThatRequiresNothing() {
        assertThat(SecurityLevel.ENCRYPTED.isAtLeast(SecurityLevel.PLAINTEXT)).isTrue();
    }

    @Test
    void everyLevelIsAtLeastItselfSoStayingAtOneIsNeverAStepDown() {
        for (final SecurityLevel level : SecurityLevel.values()) {
            assertThat(level.isAtLeast(level))
                    .as("a phase that may follow itself would otherwise be reported as a downgrade "
                            + "into itself")
                    .isTrue();
        }
    }

    @Test
    void theConstantsAreDeclaredWeakestFirstSoTheEnumsOwnOrderAgreesWithTheRelation() {
        final SecurityLevel[] levels = SecurityLevel.values();

        for (int stronger = 0; stronger < levels.length; stronger++) {
            for (int weaker = 0; weaker < stronger; weaker++) {
                assertThat(levels[stronger].isAtLeast(levels[weaker]))
                        .as(levels[stronger] + " is declared after " + levels[weaker]
                                + " and must therefore ask for at least as much")
                        .isTrue();
                assertThat(levels[weaker].isAtLeast(levels[stronger]))
                        .as(levels[weaker] + " is declared before " + levels[stronger]
                                + " and must therefore ask for strictly less")
                        .isFalse();
            }
        }
    }

    @Test
    void comparingAgainstNoLevelAtAllIsRefused() {
        assertThatThrownBy(() -> SecurityLevel.ENCRYPTED.isAtLeast(null))
                .isInstanceOf(NullPointerException.class)
                .hasMessage("other");
    }
}
