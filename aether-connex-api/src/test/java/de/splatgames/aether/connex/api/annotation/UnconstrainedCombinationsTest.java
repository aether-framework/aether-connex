package de.splatgames.aether.connex.api.annotation;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// Every declaration compiled below is a counterexample this package cannot refuse on its own: an
// annotation type cannot constrain the Java type it is written on, so none of these is javac's own
// diagnostic the way a missing default value is. What each assertion states is permanent rather than
// provisional: with no processor on the compilation, javac accepts the declaration, and that is
// exactly the boundary Wire.java and Element.java document. The refusal cannot be observed from
// here at all - this harness compiles with -proc:none against a classpath carrying the annotations
// alone, and aether-connex-api reaching aether-connex-apt for the processor would be a dependency
// cycle Maven cannot build - so each assertion below names the test in aether-connex-apt that does
// perform the refusal, and that test names this one back. Wire.java and Element.java each name their
// own counterexamples of this shape in their javadoc, and every one of them has a matching probe
// here.
class UnconstrainedCombinationsTest {

    @Test
    void aBoundedStringAnnotationOnAListLeavesTheListsOwnCountUnstated(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Wire;
                import java.util.List;

                record Probe(@Wire.Text(maxBytes = 16) List<String> tags) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("javac accepts this with no processor running; the refusal lives in "
                        + "PacketProcessorWireTest#aBoundedStringAnnotationOnAListComponentIsRefused "
                        + "in aether-connex-apt, because "
                        + "@Wire.Text is not restricted to String and bounds only each element's "
                        + "byte count, leaving the list's own element count - and therefore the "
                        + "total bytes a peer can make this field allocate - unstated")
                .isTrue();
    }

    @Test
    void aVariableLengthEncodingOnAStringFieldNamesNoMaximumAtAll(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Wire;

                record Probe(@Wire(Wire.Encoding.INT) String username) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("javac accepts this with no processor running; the refusal lives in "
                        + "PacketProcessorWireTest#aFixedWidthEncodingOnAStringComponentIsRefused "
                        + "in aether-connex-apt, because "
                        + "Wire.Encoding.INT names a read of PacketBuffer#readInt(), which produces "
                        + "an int and can never produce the field's declared String - a mismatch "
                        + "between the read named and the Java type it lands on, not the missing "
                        + "maximum the mandatory-maximum mechanism prevents; the mechanism has "
                        + "nothing to enforce here because INT names a read that takes no maximum "
                        + "in the first place")
                .isTrue();
    }

    @Test
    void twoAnnotationsFromThisPackageOnOneFieldNameTwoMutuallyExclusiveReads(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Wire;

                record Probe(@Wire(Wire.Encoding.INT) @Wire.Text(maxBytes = 16) String username) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("javac accepts this with no processor running; the refusal lives in "
                        + "PacketProcessorWireTest#twoAnnotationsFromTheFamilyOnOneComponentAreRefused "
                        + "in aether-connex-apt, because "
                        + "@Wire and @Wire.Text on the same field each name a read of their own with "
                        + "no published rule saying which one a generated codec would honor")
                .isTrue();
    }

    @Test
    void anElementTextsAnnotationOnAPlainStringFieldClaimsARepetitionTheFieldDoesNotHave(
            @TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;

                record Probe(@Element.Texts(maxElements = 8, maxBytes = 16) String tag) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("javac accepts this with no processor running; the refusal lives in "
                        + "PacketProcessorElementTest#anElementTextsAnnotationOnAPlainStringComponentIsRefused "
                        + "in aether-connex-apt, because "
                        + "Element.Texts is not restricted to a repetition of String and compiles "
                        + "on a plain String field, stating a count for a repetition the field does "
                        + "not have")
                .isTrue();
    }

    @Test
    void twoElementAnnotationsOnOneFieldNameTwoMutuallyExclusiveReads(@TempDir final Path work)
            throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Element;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import java.util.List;

                record Probe(
                        @Element(maxElements = 8, of = Wire.Encoding.VAR_INT)
                        @Element.Texts(maxElements = 8, maxBytes = 16)
                        List<Integer> ids) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("javac accepts this with no processor running; the refusal lives in "
                        + "PacketProcessorElementTest#twoElementAnnotationsOnOneComponentAreRefused "
                        + "in aether-connex-apt, because "
                        + "@Element and @Element.Texts on the same field each name a read of their "
                        + "own with no published rule saying which one a generated codec would "
                        + "honor")
                .isTrue();
    }

    private record Compilation(boolean succeeded, List<Diagnostic<? extends JavaFileObject>> diagnostics) {
    }

    private static Compilation compile(final Path work, final String source)
            throws IOException, URISyntaxException {
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler)
                .as("this check needs a JDK, because the claim being checked is what javac does "
                        + "with the declaration rather than what a processor would do with it")
                .isNotNull();

        final Path probe = Files.writeString(work.resolve("Probe.java"), source, StandardCharsets.UTF_8);
        final Path output = Files.createDirectories(work.resolve("classes"));
        final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        try (StandardJavaFileManager files =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            // -proc:none is part of the claim rather than a convenience, and today it is a no-op:
            // implicit annotation processing has been off by default since JDK 23, and this test
            // classpath carries no processor service file for one to discover anyway. It becomes
            // load-bearing the moment aether-connex-apt reaches this classpath, and it stays here so
            // that arrival does not silently change what this test is proving.
            final List<String> options = List.of(
                    "-proc:none",
                    "-classpath", compiledAnnotations(),
                    "-d", output.toString());
            final boolean succeeded = compiler
                    .getTask(null, files, diagnostics, options, null, files.getJavaFileObjects(probe))
                    .call();
            return new Compilation(succeeded, diagnostics.getDiagnostics());
        }
    }

    private static String compiledAnnotations() throws URISyntaxException {
        return Path.of(Wire.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }
}
