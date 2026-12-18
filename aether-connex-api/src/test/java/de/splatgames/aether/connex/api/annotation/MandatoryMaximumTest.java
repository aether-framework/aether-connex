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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

class MandatoryMaximumTest {

    private static final String MISSING_ELEMENT = "compiler.err.annotation.missing.default.value";

    @Test
    void aStringFieldAnnotatedWithoutItsMaximumDoesNotCompile(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Wire;

                record Probe(@Wire.Text String username) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("a string field that never says how many bytes it will allocate for a peer "
                        + "must not compile")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error rather than any other "
                        + "compilation failure the probe happens to have")
                .contains(MISSING_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the element that was left out")
                .anyMatch(message -> message.contains("maxBytes"));
    }

    @Test
    void aByteArrayFieldAnnotatedWithoutItsMaximumDoesNotCompile(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.Wire;

                record Probe(@Wire.Bytes byte[] challenge) {
                }
                """);

        assertThat(compilation.succeeded())
                .as("a byte array field that never says how large an allocation it permits must "
                        + "not compile")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error")
                .contains(MISSING_ELEMENT);
        assertThat(compilation.errorMessages())
                .as("the error must name the element that was left out")
                .anyMatch(message -> message.contains("maxLength"));
    }

    @Test
    void aPacketDeclaredWithoutItsPhaseAndDirectionDoesNotCompile(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.PacketType;

                @PacketType
                record Probe() {
                }
                """);

        assertThat(compilation.succeeded())
                .as("a packet filed under no phase and no direction must not compile")
                .isFalse();
        assertThat(compilation.errorCodes())
                .as("the refusal must be javac's own missing-element error")
                .anyMatch(code -> code.startsWith(MISSING_ELEMENT));
        assertThat(compilation.errorMessages())
                .as("the error must name both elements that were left out")
                .anyMatch(message -> message.contains("phase") && message.contains("direction"));
    }

    @Test
    void theSameDeclarationsCompileOnceEveryMaximumIsStated(@TempDir final Path work) throws Exception {
        final Compilation compilation = compile(work, """
                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                record Probe(
                        @Wire.Text(maxBytes = 16) String username,
                        @Wire.Bytes(maxLength = 512) byte[] challenge,
                        @Wire(Wire.Encoding.VAR_INT) int protocolVersion) {
                }
                """);

        assertThat(compilation.errorMessages())
                .as("the three tests above prove a refusal only if the same probe, with each "
                        + "maximum stated, is accepted")
                .isEmpty();
        assertThat(compilation.succeeded())
                .as("a fully bounded declaration must compile")
                .isTrue();
    }

    private record Compilation(boolean succeeded, List<Diagnostic<? extends JavaFileObject>> diagnostics) {

        private List<String> errorCodes() {
            return errors().map(Diagnostic::getCode).toList();
        }

        private List<String> errorMessages() {
            return errors().map(diagnostic -> diagnostic.getMessage(null)).toList();
        }

        private Stream<Diagnostic<? extends JavaFileObject>> errors() {
            return this.diagnostics.stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR);
        }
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
