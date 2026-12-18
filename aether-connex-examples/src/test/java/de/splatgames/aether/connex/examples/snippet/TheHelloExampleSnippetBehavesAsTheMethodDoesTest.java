package de.splatgames.aether.connex.examples.snippet;

import de.splatgames.aether.connex.examples.hello.HelloExample;
import de.splatgames.aether.connex.examples.hello.HelloProtocol;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

class TheHelloExampleSnippetBehavesAsTheMethodDoesTest {

    @TempDir
    private static Path work;

    private static SnippetCompiler.Compilation compiled;

    @BeforeAll
    static void compileTheExampleAsItIsWritten() throws Exception {
        final Path file = ExampleSources.mainSources().resolve("hello/HelloExample.java");
        final SnippetExtractor.Snippet example =
                SnippetExtractor.snippetsIn(file, ExampleSources.read(file)).getFirst();
        compiled = SnippetCompiler.compile(work, example.compilationUnitName(), example.body());

        assertThat(compiled.succeeded()).as(compiled.report()).isTrue();
    }

    @Test
    @Timeout(30)
    void theExampleAsWrittenPrintsWhatTheMethodBesideItReturns() throws Exception {
        final String printed = printedByTheExample("ada");

        assertThat(printed)
                .as("the class-level example and greetOverALoopbackSocket are two spellings of one "
                        + "conversation, and a reader following the spelling in the comment has to "
                        + "arrive where the method arrives")
                .isEqualTo(HelloExample.greetOverALoopbackSocket("ada"));
    }

    @Test
    @Timeout(30)
    void theExampleAsWrittenEndsARefusedHelloWithTheFailureTheMethodEndsItWith() {
        final String refused = "a".repeat(HelloProtocol.LARGEST_NAME + 1);
        final Throwable fromTheMethod = catchThrowable(() -> HelloExample.greetOverALoopbackSocket(refused));
        assertThat(fromTheMethod)
                .as("a name past the read's own limit is refused by the peer, which closes rather "
                        + "than answering - the case the example is being held to here")
                .isInstanceOf(IOException.class);

        final Throwable fromTheExample = catchThrowable(() -> runTheExample(refused));

        assertThat(fromTheExample)
                .as("an example that waits for a greeting a closing peer will never send, and then "
                        + "reads the nothing it was handed, throws a NullPointerException where the "
                        + "method it stands for throws this")
                .isInstanceOf(fromTheMethod.getClass())
                .hasMessage(fromTheMethod.getMessage());
    }

    private static void runTheExample(final String name) throws Exception {
        SnippetCompiler.run(compiled, Map.of("name", name));
    }

    private static String printedByTheExample(final String name) throws Exception {
        final PrintStream originalOut = System.out;
        final ByteArrayOutputStream captured = new ByteArrayOutputStream();
        System.setOut(new PrintStream(captured, true, StandardCharsets.UTF_8));
        try {
            runTheExample(name);
        } finally {
            System.setOut(originalOut);
        }
        return captured.toString(StandardCharsets.UTF_8).strip();
    }
}
