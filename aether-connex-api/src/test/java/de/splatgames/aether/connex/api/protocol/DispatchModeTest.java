package de.splatgames.aether.connex.api.protocol;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DispatchModeTest {

    @Test
    void publishesRunningOnTheEventLoopAndOrderedOffloadAndNoThirdMode() {
        assertThat(DispatchMode.values())
                .as("a third value is the one a caller would reach for to get parallelism inside "
                        + "one connection, and the refusal is that there is nothing to reach for")
                .containsExactly(DispatchMode.EVENT_LOOP, DispatchMode.ORDERED_OFFLOAD);
    }

    @Test
    void publishesNoModeWhoseNameOffersToDropTheOrdering() {
        for (final DispatchMode mode : DispatchMode.values()) {
            assertThat(mode.name())
                    .as("a mode added later under a name this test does not know would still be "
                            + "caught by the count above, and a name saying unordered is caught here")
                    .doesNotContain("UNORDERED");
        }
    }

    @Test
    void refusesToLookUpAnUnorderedModeByName() {
        assertThatThrownBy(() -> DispatchMode.valueOf("UNORDERED"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("UNORDERED");
    }

    @Test
    void namesTheEventLoopFirstSoThatTheDefaultReadsAsTheDefault() {
        assertThat(DispatchMode.values()[0])
                .as("the first constant is what a reader takes for the ordinary case, and it is also "
                        + "what every phase runs on today")
                .isEqualTo(DispatchMode.EVENT_LOOP);
    }
}
