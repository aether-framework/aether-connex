package de.splatgames.aether.connex.examples.snippet;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SnippetExtractionTest {

    private static final Path PROBE = Path.of("Probe.java");

    @Test
    void aBodyRunsToItsOwnClosingBraceRatherThanToTheFirstOneItContains() {
        final String source = """
                /**
                 * {@snippet lang=java :
                 * if (ready) {
                 *     go();
                 * }
                 * }
                 */
                public final class Probe {
                }
                """;

        assertThat(SnippetExtractor.snippetsIn(PROBE, source))
                .singleElement()
                .extracting(SnippetExtractor.Snippet::body)
                .isEqualTo("""
                        if (ready) {
                            go();
                        }
                        """);
    }

    @Test
    void aBraceInsideAStringLiteralDoesNotCloseABody() {
        final String source = """
                /**
                 * {@snippet lang=java :
                 * say("}");
                 * }
                 */
                public final class Probe {
                }
                """;

        assertThat(SnippetExtractor.snippetsIn(PROBE, source))
                .singleElement()
                .extracting(SnippetExtractor.Snippet::body)
                .isEqualTo("say(\"}\");\n");
    }

    @Test
    void aBraceInsideALineCommentDoesNotCloseABody() {
        final String source = """
                /**
                 * {@snippet lang=java :
                 * // closes nothing: }
                 * go();
                 * }
                 */
                public final class Probe {
                }
                """;

        assertThat(SnippetExtractor.snippetsIn(PROBE, source))
                .singleElement()
                .extracting(SnippetExtractor.Snippet::body)
                .isEqualTo("// closes nothing: }\ngo();\n");
    }

    @Test
    void aBodysOwnIndentationSurvivesTheJavadocPrefixComingOff() {
        final String source = """
                /**
                 * {@snippet lang=java :
                 * outer();
                 *     indented();
                 *
                 * afterABlankLine();
                 * }
                 */
                public final class Probe {
                }
                """;

        assertThat(SnippetExtractor.snippetsIn(PROBE, source))
                .singleElement()
                .extracting(SnippetExtractor.Snippet::body)
                .isEqualTo("outer();\n    indented();\n\nafterABlankLine();\n");
    }

    @Test
    void bothOfTheTwoExamplesAFileCarriesAreFound() {
        final String source = """
                /**
                 * {@snippet lang=java :
                 * first();
                 * }
                 */
                public final class Probe {

                    /**
                     * {@snippet lang=java :
                     * second();
                     * }
                     */
                    public void method() {
                    }
                }
                """;

        assertThat(SnippetExtractor.snippetsIn(PROBE, source))
                .extracting(SnippetExtractor.Snippet::body)
                .containsExactly("first();\n", "second();\n");
    }

    @Test
    void anExampleThatNeverClosesIsReportedRatherThanTruncated() {
        final String source = """
                /**
                 * {@snippet lang=java :
                 * if (ready) {
                 *     go();
                 */
                public final class Probe {
                }
                """;

        assertThatThrownBy(() -> SnippetExtractor.snippetsIn(PROBE, source))
                .as("a body read past its own end would be compiled as something the file does not "
                        + "contain, and a check that reports on text nobody wrote is worse than none")
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("never closes");
    }

    @Test
    void anExampleBoundToAFileIsNotReadAsAnInlineOne() {
        final String source = """
                /**
                 * {@snippet file="Fragment.java" region="body"}
                 */
                public final class Probe {
                }
                """;

        assertThat(SnippetExtractor.snippetsIn(PROBE, source))
                .as("nothing is extracted from a bound snippet, which is why the check that no "
                        + "example is bound reads the openings rather than the bodies")
                .isEmpty();
        assertThat(SnippetExtractor.snippetOpeningLinesIn(source)).containsExactly(2);
    }

    @Test
    void aTopLevelPublicRecordIsFoundOnTheLineItIsDeclaredOn() {
        final String source = """
                package probe;

                /**
                 * Documented.
                 */
                public record Probe(String name) {
                }
                """;

        assertThat(SnippetExtractor.publicTypesIn(PROBE, source))
                .containsExactly(new SnippetExtractor.PublicType(PROBE, "Probe", 6));
    }

    @Test
    void aPublicMemberOfATypeIsNotMistakenForATypeOfItsOwn() {
        final String source = """
                package probe;

                final class Probe {

                    public static final int LIMIT = 1;

                    public void method() {
                    }
                }
                """;

        assertThat(SnippetExtractor.publicTypesIn(PROBE, source))
                .as("a package-private class carries no published example, and neither a field nor "
                        + "a method of one is a type")
                .isEmpty();
    }

    @Test
    void aPackageInfoDeclaresNoPublicType() {
        final String source = """
                /**
                 * Documented.
                 */
                package probe;
                """;

        assertThat(SnippetExtractor.publicTypesIn(PROBE, source)).isEqualTo(List.of());
    }
}
