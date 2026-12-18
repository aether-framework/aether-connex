package de.splatgames.aether.connex.core.internal;

import de.splatgames.aether.connex.core.internal.logging.RecordedLogs;
import io.netty.util.ResourceLeakDetector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class StartupChecksTest {

    private ResourceLeakDetector.Level level;

    @BeforeEach
    void rememberWhatTheDetectorWasSetTo() {
        this.level = ResourceLeakDetector.getLevel();
        StartupChecks.forgetThatItReportedForTests();
    }

    @AfterEach
    void putTheDetectorBack() {
        ResourceLeakDetector.setLevel(this.level);
        StartupChecks.forgetThatItReportedForTests();
    }

    @Test
    void theReportIsOneBlockAndNamesWhatItCouldNotCheckAsWellAsWhatItDid() {
        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(StartupChecks.class, Level.TRACE)) {
            StartupChecks.reportOnce();
            lines = logs.messages();
        }

        assertThat(lines)
                .as("one block rather than a line per item: a checklist read one line at a time "
                        + "through a log is a checklist nobody reads as a list")
                .hasSize(1);
        assertThat(lines.get(0))
                .as("an item nothing can check is on the list anyway, because the one quietly left "
                        + "off is the one a deployment forgets - the trust material, the frame limit "
                        + "and what a phase should have declared are all of that kind")
                .contains("not checked here, and on the list anyway")
                .contains("trust material")
                .contains("maximum frame length")
                .contains("security level");
        assertThat(lines.get(0))
                .as("and what it did check is named with its answer, not merely counted")
                .contains("Netty")
                .contains("leak detector");
    }

    @Test
    void aDisabledLeakDetectorIsReportedAsNotPassedRatherThanPassedQuietly() {
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.DISABLED);

        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(StartupChecks.class, Level.TRACE)) {
            StartupChecks.reportOnce();
            lines = logs.messages();
        }

        assertThat(lines.get(0))
                .as("a buffer nobody released is never reported at all with the detector off, which "
                        + "is a property of this deployment rather than a mistake in a protocol - so "
                        + "it is said and nothing refuses to start over it")
                .contains("not passed:")
                .contains("DISABLED");
    }

    @Test
    void aDeploymentThatPassesEverythingCheckableSaysNothingAboutHavingNotPassed() {
        ResourceLeakDetector.setLevel(ResourceLeakDetector.Level.SIMPLE);

        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(StartupChecks.class, Level.TRACE)) {
            StartupChecks.reportOnce();
            lines = logs.messages();
        }

        assertThat(lines.get(0))
                .as("the control for the test above: \"not passed\" has to be absent when nothing "
                        + "failed, or its presence there says nothing")
                .doesNotContain("not passed:");
    }

    @Test
    void theReportIsWrittenOncePerVirtualMachineRatherThanPerCallerThatAsksForIt() {
        final List<String> lines;
        try (RecordedLogs logs = RecordedLogs.capturing(StartupChecks.class, Level.TRACE)) {
            StartupChecks.reportOnce();
            StartupChecks.reportOnce();
            StartupChecks.reportOnce();
            lines = logs.messages();
        }

        assertThat(lines)
                .as("this describes a deployment and not a connection, and it is called from the one "
                        + "place every path to a connection goes through - so a second line would be "
                        + "one per channel an application builds")
                .hasSize(1);
    }
}
