package de.splatgames.aether.connex.examples.hello;

import org.junit.jupiter.api.Test;
import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClass;

// Which base class each subclass extends and which shared interface it implements is already
// checked by the compiler at every build - HelloOverALocalChannelTest.java and
// HelloOverAnEmbeddedChannelTest.java would not compile without both - so a runtime assertion of
// that same fact would be unable to fail and would prove nothing this file is not already trusting.
// What the compiler cannot check is whether the platform actually discovers and runs each subclass,
// which is what this class asserts instead, by running them.
class TheSameExampleAtBothTiersTest {

    @Test
    void bothTierSubclassesAreShapedSoSurefiresDefaultInclusionPatternStillFindsThem() {
        // maven-surefire-plugin's own default inclusions are **/Test*.java, **/*Test.java,
        // **/*Tests.java and **/*TestCase.java. A rename that drops that shape compiles perfectly
        // well - nothing here references the class by a file-scanning pattern - and then Surefire
        // simply never runs it again, silently. This is the one part of "discovered and executed"
        // that running the two classes directly, below, cannot observe, because a direct
        // org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder#selectClass(Class) selects
        // by class object rather than by the name pattern Surefire scans for.
        assertThat(HelloOverALocalChannelTest.class.getSimpleName())
                .as("HelloOverALocalChannelTest's own name still matches a Surefire default inclusion")
                .matches("(Test.+|.+Test|.+Tests|.+TestCase)");
        assertThat(HelloOverAnEmbeddedChannelTest.class.getSimpleName())
                .as("HelloOverAnEmbeddedChannelTest's own name still matches a Surefire default inclusion")
                .matches("(Test.+|.+Test|.+Tests|.+TestCase)");
    }

    @Test
    void neitherTierSubclassIsSkippedOrGivenSetupOfItsOwnThatChangesTheConversation() {
        final LauncherDiscoveryRequest request = LauncherDiscoveryRequestBuilder.request()
                .selectors(
                        selectClass(HelloOverALocalChannelTest.class),
                        selectClass(HelloOverAnEmbeddedChannelTest.class))
                .build();
        final Launcher launcher = LauncherFactory.create();
        final SummaryGeneratingListener listener = new SummaryGeneratingListener();
        launcher.registerTestExecutionListeners(listener);

        launcher.execute(request);
        final TestExecutionSummary summary = listener.getSummary();

        assertThat(summary.getTestsFoundCount())
                .as("the platform launcher actually discovers a test in both subclasses")
                .isEqualTo(2);
        assertThat(summary.getTestsSkippedCount())
                .as("neither subclass is @Disabled, which would otherwise pass this build silently")
                .isZero();
        assertThat(summary.getTestsFailedCount())
                .as("neither subclass fails its own setup - a @RegisterExtension or @TempDir field "
                        + "wired to something that does not exist, or an instance initializer or an "
                        + "explicit constructor doing work of its own, would fail here rather than "
                        + "passing")
                .isZero();
        assertThat(summary.getTestsSucceededCount())
                .as("both subclasses ran the one shared conversation and it passed at both tiers")
                .isEqualTo(2);
    }
}
