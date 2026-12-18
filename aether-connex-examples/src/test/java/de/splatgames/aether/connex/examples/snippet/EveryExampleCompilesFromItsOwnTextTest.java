package de.splatgames.aether.connex.examples.snippet;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class EveryExampleCompilesFromItsOwnTextTest {

    private static List<SnippetExtractor.PublicType> publicTypes;
    private static List<SnippetExtractor.Snippet> examples;

    @TempDir
    private Path work;

    @BeforeAll
    static void readTheModulesOwnSources() throws URISyntaxException, IOException {
        publicTypes = new ArrayList<>();
        examples = new ArrayList<>();
        for (final Path file : ExampleSources.documentedTypeSources()) {
            final String source = ExampleSources.read(file);
            publicTypes.addAll(SnippetExtractor.publicTypesIn(file, source));
            examples.addAll(SnippetExtractor.snippetsIn(file, source));
        }
    }

    @Test
    void everyPublicTypeInThisModuleCarriesAnExampleAboveItsDeclaration() {
        final List<String> without = new ArrayList<>();
        for (final SnippetExtractor.PublicType type : publicTypes) {
            final boolean documented = examples.stream()
                    .anyMatch(example -> example.file().equals(type.file()) && example.line() < type.line());
            if (!documented) {
                without.add(type.name());
            }
        }

        assertThat(without)
                .as("a public type with no example is a type this check says nothing about, so the "
                        + "check is only worth what this list being empty is worth")
                .isEmpty();
    }

    @Test
    void theScanYieldsAnExamplesLiteralTextRatherThanAnEmptyBody() {
        final SnippetExtractor.Snippet example = examples.stream()
                .filter(candidate -> candidate.typeName().equals("AcceptorBoundHelloPacket"))
                .findFirst()
                .orElseThrow();

        assertThat(example.body())
                .as("what is compiled is the characters a reader sees, javadoc prefixes removed and "
                        + "nothing else changed - an extraction that quietly yielded nothing would "
                        + "make every compilation below pass")
                .isEqualTo("""
                        // Travels TO_ACCEPTOR, and arrives at an AcceptorBoundHelloListener on the accepting end.
                        connection.send(new AcceptorBoundHelloPacket("ada"));
                        """);
    }

    @Test
    void everyExampleCompilesAgainstTheApiItNames() throws IOException {
        assertThat(examples).as("the module ships examples for this to have anything to say").isNotEmpty();

        final List<String> broken = new ArrayList<>();
        for (final SnippetExtractor.Snippet example : examples) {
            final SnippetCompiler.Compilation compilation =
                    SnippetCompiler.compile(this.work, example.compilationUnitName(), example.body());
            if (!compilation.succeeded()) {
                broken.add(example.where() + System.lineSeparator() + compilation.report());
            }
        }

        assertThat(broken)
                .as("every example in this module is compiled from its own text against the same "
                        + "classpath the module is built with, so one naming an API that no longer "
                        + "exists fails here rather than in a reader's editor")
                .isEmpty();
    }

    @Test
    void anExampleNamingATypeThatHasBeenRenamedFailsToCompile() throws IOException {
        final SnippetCompiler.Compilation compilation = compileWith(
                "AcceptorBoundHelloPacket", "AcceptorBoundHelloPacketRenamed");

        assertThat(compilation.errors())
                .as("renaming the packet type an example constructs is the drift this check exists "
                        + "for, and it has to be the compiler that notices")
                .isNotEmpty()
                .anySatisfy(error -> assertThat(error)
                        .contains("cannot find symbol")
                        .contains("AcceptorBoundHelloPacketRenamed"));
    }

    @Test
    void anExampleCallingAMethodThatHasBeenRenamedFailsToCompile() throws IOException {
        final SnippetCompiler.Compilation compilation = compileWith(
                "acceptorListeners()", "acceptorListenersRenamed()");

        assertThat(compilation.errors())
                .isNotEmpty()
                .anySatisfy(error -> assertThat(error)
                        .contains("cannot find symbol")
                        .contains("acceptorListenersRenamed"));
    }

    @Test
    void anExampleCallingAMethodWithAnArgumentItDoesNotTakeFailsToCompile() throws IOException {
        final SnippetCompiler.Compilation compilation = compileWith(
                "acceptorListeners()", "acceptorListeners(\"ada\")");

        assertThat(compilation.errors())
                .as("a signature that changed under an example is drift a rename check alone misses")
                .isNotEmpty()
                .anySatisfy(error -> assertThat(error).contains("acceptorListeners"));
    }

    @Test
    void everyExampleIsWrittenInlineRatherThanBoundToACompiledFile() throws URISyntaxException, IOException {
        final List<String> bound = new ArrayList<>();
        for (final Path file : ExampleSources.filesUnderMainSources()) {
            final String source = ExampleSources.read(file);
            for (final int line : SnippetExtractor.snippetOpeningLinesIn(source)) {
                final String text = SnippetExtractor.lineAt(source, line).strip();
                if (!text.endsWith(SnippetExtractor.INLINE_OPENING)) {
                    bound.add(file.getFileName() + ":" + line + " " + text);
                }
            }
        }

        assertThat(bound)
                .as("an example bound to a file through snippet-path resolves in Maven and not in "
                        + "the editor this module exists to be read in, and it is also the one form "
                        + "the scan above would silently skip")
                .isEmpty();
    }

    @Test
    void thisModuleBindsNothingThroughSnippetPath() throws URISyntaxException {
        final String pom = ExampleSources.read(ExampleSources.moduleRoot().resolve("pom.xml"));

        assertThat(pom)
                .as("--snippet-path has no element of its own in maven-javadoc-plugin, so it can "
                        + "only arrive through additionalOptions, and neither belongs here")
                .doesNotContain("snippet-path")
                .doesNotContain("additionalOptions");
    }

    @Test
    void theMechanismSaysInItsOwnSourceWhatCompilingAnExampleCannotCatch() throws URISyntaxException {
        final Path mechanism = ExampleSources.moduleRoot()
                .resolve("src/test/java/de/splatgames/aether/connex/examples/snippet/SnippetCompiler.java");

        assertThat(ExampleSources.read(mechanism))
                .as("whoever leans on this check reads the thing that runs it, so the limit is "
                        + "written there rather than left to be assumed")
                .contains("It does not catch an example that compiles and demonstrates the wrong thing.");
    }

    @Test
    void thisModuleDoesNotClaimItsExamplesCannotDriftFromTheApiTheyShow() throws URISyntaxException {
        final String pom = ExampleSources.read(ExampleSources.moduleRoot().resolve("pom.xml"));

        assertThat(pom)
                .as("the module's own description is the first thing read about it, and a compile "
                        + "check cannot make drift impossible")
                .doesNotContain("cannot drift");
    }

    private SnippetCompiler.Compilation compileWith(final String original, final String replacement)
            throws IOException {
        final SnippetExtractor.Snippet example = examples.stream()
                .filter(candidate -> candidate.typeName().equals("HelloProtocol"))
                .findFirst()
                .orElseThrow();
        final String mutated = example.body().replace(original, replacement);
        assertThat(mutated).as("the mutation has to reach the example it means to break").isNotEqualTo(example.body());
        return SnippetCompiler.compile(this.work, "Mutated" + example.compilationUnitName(), mutated);
    }
}
