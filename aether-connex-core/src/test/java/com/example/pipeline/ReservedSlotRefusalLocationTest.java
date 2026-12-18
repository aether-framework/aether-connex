package com.example.pipeline;

import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

// Outside de.splatgames.aether.connex on purpose: a test inside those packages cannot tell a
// location that names the caller from one that names the first framework frame it found.
class ReservedSlotRefusalLocationTest {

    @Test
    void theRefusalNamesTheLineThatAskedForTheSlotRatherThanAFrameInsideTheFramework() {
        final StackTraceElement here = new Throwable().getStackTrace()[0];
        final ProtocolDefinitionException failure = catchThrowableOfType(ProtocolDefinitionException.class,
                () -> PipelineSlots.userSlot(PipelineSlots.FRAME_DECODER));

        assertThat(failure.problems()).singleElement().satisfies(problem -> {
            assertThat(problem.location().getClassName())
                    .isEqualTo(ReservedSlotRefusalLocationTest.class.getName());
            assertThat(problem.location().getFileName()).isEqualTo("ReservedSlotRefusalLocationTest.java");
            assertThat(problem.location().getLineNumber()).isEqualTo(here.getLineNumber() + 2);
        });
    }
}
