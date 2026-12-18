package de.splatgames.aether.connex.examples.snippet;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// The README's five-minute start claims to be the body of a method this repository compiles and
// runs, rather than prose describing one. That claim is worth exactly what checks it: a start that
// has drifted from the code teaches a reader something that does not work, and it drifts silently
// because nobody compiles a README.
//
// So the two blocks are compared against the sources they were taken from. What runs them is not
// here - HelloOverALocalChannelTest and HelloOverAnEmbeddedChannelTest already do - and what this
// adds is that the file a reader opens first is the same text.
class TheReadmeStartIsTheExampleItClaimsToBeTest {

    private static final String FENCE = "```";

    @Test
    void theProtocolBlockIsTheProtocolMethodThisRepositoryBuilds() throws Exception {
        assertThat(normalized(readmeBlock(0)))
                .as("the first block is HelloProtocol.protocol's own body, so a phase or a "
                        + "registration changing there changes here or fails")
                .isEqualTo(normalized(bodyOf("hello/HelloProtocol.java", "return new PacketRegistry()",
                        "                .build();")));
    }

    @Test
    void theExchangeBlockIsTheSnippetOnTheExampleThisRepositoryRuns() throws Exception {
        final String snippet = HelloSnippetText.body();

        assertThat(normalized(readmeBlock(1)))
                .as("the second block is the snippet on HelloExample, which "
                        + "EveryExampleCompilesFromItsOwnTextTest already compiles and the two tier "
                        + "tests already run - so this pins the README to something executed rather "
                        + "than to something merely present")
                .isEqualTo(normalized(snippet));
    }

    @Test
    void theReadmeHasTheTwoBlocksThisTestReadsRatherThanFewer() throws Exception {
        assertThat(javaBlocksInTheReadme())
                .as("both tests above pass over a README with no blocks in it as readily as over a "
                        + "correct one; this is the control that says there were two to compare")
                .hasSizeGreaterThanOrEqualTo(2);
    }

    private static String readmeBlock(final int index) throws Exception {
        final List<String> blocks = javaBlocksInTheReadme();
        assertThat(blocks).hasSizeGreaterThan(index);
        return blocks.get(index);
    }

    private static List<String> javaBlocksInTheReadme() throws URISyntaxException, IOException {
        final Path readme = ExampleSources.moduleRoot().getParent().resolve("README.md");
        final List<String> blocks = new ArrayList<>();
        final StringBuilder current = new StringBuilder();
        boolean inside = false;
        for (final String line : ExampleSources.read(readme).split("\n", -1)) {
            if (line.startsWith(FENCE + "java")) {
                inside = true;
                current.setLength(0);
                continue;
            }
            if (inside && line.startsWith(FENCE)) {
                inside = false;
                blocks.add(current.toString());
                continue;
            }
            if (inside) {
                current.append(line).append('\n');
            }
        }
        return blocks;
    }

    private static String bodyOf(final String relative, final String first, final String last)
            throws URISyntaxException, IOException {
        final String source = ExampleSources.read(ExampleSources.mainSources().resolve(relative));
        final int start = source.indexOf(first);
        assertThat(start).as("the source must still contain " + first).isNotNegative();
        final int end = source.indexOf(last, start);
        assertThat(end).as("the source must still contain " + last).isNotNegative();
        return source.substring(start, end + last.length());
    }

    // Whitespace and indentation are the README's business: a block indented for a fenced code block
    // and a body indented for a method are the same text and must not fail this for being laid out
    // differently.
    private static String normalized(final String text) {
        final StringBuilder out = new StringBuilder();
        for (final String line : text.split("\n", -1)) {
            final String trimmed = line.strip();
            if (!trimmed.isEmpty()) {
                out.append(trimmed).append('\n');
            }
        }
        return out.toString();
    }
}
