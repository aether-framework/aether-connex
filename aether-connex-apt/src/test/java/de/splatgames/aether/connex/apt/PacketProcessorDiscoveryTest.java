package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// Every other test of this processor hands it to javac as an instance. That is a real test of what
// the processor does and it is not a test of what a user does: a user puts this artifact on their
// annotation processor path and annotates a record, and javac finds the processor through the
// service registration in META-INF. Nothing in this repository had ever compiled an annotated packet
// that way, so nothing had ever exercised the registration, the supported-annotation declaration or
// the supported source version - each of which can be wrong while every existing test passes.
//
// The compilation below therefore hands over no processor at all. It sets -processorpath to the same
// classpath this test runs on, which carries this module's own classes and its META-INF, and lets
// javac discover what is there.
class PacketProcessorDiscoveryTest {

    private static final String PACKET = """
            package probe;

            import de.splatgames.aether.connex.api.annotation.PacketType;
            import de.splatgames.aether.connex.api.annotation.Wire;
            import de.splatgames.aether.connex.api.buffer.PacketBuffer;
            import de.splatgames.aether.connex.api.packet.Packet;
            import de.splatgames.aether.connex.api.packet.PacketListener;
            import de.splatgames.aether.connex.api.protocol.PacketDirection;

            @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
            public record Discovered(@Wire(Wire.Encoding.VAR_INT) int seat)
                    implements Packet<Discovered.Listener> {

                public interface Listener extends PacketListener {
                }

                @Override
                public void write(final PacketBuffer buffer) {
                    buffer.writeVarInt(this.seat);
                }

                @Override
                public void handle(final Listener listener) {
                }
            }
            """;

    @Test
    void anAnnotatedPacketIsGeneratedForWhenJavacFindsTheProcessorItself(@TempDir final Path work)
            throws IOException {
        final Path generated = compileLettingJavacFindTheProcessor(work, "-proc:full");

        assertThat(generated.resolve("probe").resolve("DiscoveredCodec.java"))
                .as("this is the path a user's build takes: the processor is found through its "
                        + "service registration rather than handed over, so the registration, the "
                        + "annotations it declares support for and the source version it claims are "
                        + "all exercised here and nowhere else")
                .exists();
    }

    @Test
    void thatSameCompilationGeneratesNothingWhenDiscoveryIsTurnedOff(@TempDir final Path work)
            throws IOException {
        final Path generated = compileLettingJavacFindTheProcessor(work, "-proc:none");

        assertThat(generated.resolve("probe").resolve("DiscoveredCodec.java"))
                .as("the control for the test above. A compilation that generated nothing because "
                        + "the processor was never found looks exactly like one that succeeded, so "
                        + "the first test only means something if this one can tell them apart - and "
                        + "it is what a build with proc unset does, which had no default from JDK 21 "
                        + "and was unset in every pom here until this row set it")
                .doesNotExist();
    }

    private static Path compileLettingJavacFindTheProcessor(final Path work, final String processing)
            throws IOException {
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler)
                .as("these checks need a JDK, because what is under test is what javac does on its own")
                .isNotNull();

        final Path root = Files.createDirectories(work.resolve("sources"));
        final Path source = Files.writeString(root.resolve("Discovered.java"), PACKET,
                StandardCharsets.UTF_8);
        final Path generated = Files.createDirectories(work.resolve("generated-sources"));
        final Path classes = Files.createDirectories(work.resolve("classes"));
        final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        try (StandardJavaFileManager manager =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            final String classpath = System.getProperty("java.class.path");
            final List<String> options = List.of(
                    processing,
                    "-classpath", classpath,
                    // The same entries, handed to javac as the place to look for a processor. This
                    // is the -processorpath a user's build fills from their own dependency, and it
                    // is what makes the discovery real rather than a processor smuggled in on the
                    // compile classpath.
                    "-processorpath", classpath,
                    "-s", generated.toString(),
                    "-d", classes.toString());
            final JavaCompiler.CompilationTask task = compiler.getTask(null, manager, diagnostics,
                    options, null, manager.getJavaFileObjectsFromPaths(List.of(source)));
            assertThat(task.call())
                    .as("the packet itself has to compile either way; what differs between the two "
                            + "tests is whether anything was generated beside it")
                    .isTrue();
        }
        return generated;
    }
}
