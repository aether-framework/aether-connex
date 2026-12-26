package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// The same javac command run twice into the same folders has to give the same result twice. Before
// 0.1.1 the processor skipped writing a generated file that was already on the disk with the same
// text, so the second compilation never saw the codec and every class using it failed with "cannot
// find symbol". Maven and Gradle hide this, because they empty the generated folder first; a plain
// javac, an IDE build or a script does not.
class RepeatedCompilationTest {

    private static final String HELLO = """
            package probe;

            import de.splatgames.aether.connex.api.annotation.PacketType;
            import de.splatgames.aether.connex.api.annotation.Wire;
            import de.splatgames.aether.connex.api.buffer.PacketBuffer;
            import de.splatgames.aether.connex.api.packet.Packet;
            import de.splatgames.aether.connex.api.packet.PacketListener;
            import de.splatgames.aether.connex.api.protocol.PacketDirection;

            @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
            public record Hello(@Wire.Text(maxBytes = 16) String name) implements Packet<Hello.Listener> {

                public interface Listener extends PacketListener {
                    void onHello(Hello hello);
                }

                @Override
                public void write(final PacketBuffer buffer) {
                    buffer.writeString(this.name);
                }

                @Override
                public void handle(final Listener listener) {
                    listener.onHello(this);
                }
            }
            """;

    // Uses the generated codec, so it compiles only if the compiler sees HelloCodec.
    private static final String TABLE = """
            package probe;

            import de.splatgames.aether.connex.api.codec.Codec;
            import de.splatgames.aether.connex.api.protocol.PacketDirection;

            final class Table {
                static final Codec<Hello> CODEC = HelloCodec.codec();
                static final PacketDirection DIRECTION = HelloCodec.direction();

                private Table() {
                }
            }
            """;

    private record Run(boolean succeeded, List<Diagnostic<? extends JavaFileObject>> diagnostics) {

        // Errors, and the two warnings a repeated compilation used to need or cause: a file written
        // a second time while it is a source, and a generated file compiled from the source path.
        List<String> problems() {
            return this.diagnostics.stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR
                            || diagnostic.getMessage(null).contains("recreate")
                            || diagnostic.getMessage(null).contains("Implicitly compiled"))
                    .map(diagnostic -> diagnostic.getKind() + ": " + diagnostic.getMessage(null))
                    .toList();
        }
    }

    @Test
    void twiceIntoTheSameFoldersWithASeparateSourceOutput(@TempDir final Path work) throws Exception {
        final List<Path> sources = writeSources(work);
        final Path generated = Files.createDirectories(work.resolve("generated"));
        final Path classes = Files.createDirectories(work.resolve("classes"));
        final List<String> options = List.of("-s", generated.toString(), "-d", classes.toString());

        assertCleanRun(compile(sources, options), "first");
        assertCleanRun(compile(sources, options), "second, nothing changed");
    }

    @Test
    void twiceIntoTheSameFolderWhenTheGeneratedFilesGoWhereTheClassesGo(@TempDir final Path work)
            throws Exception {
        final List<Path> sources = writeSources(work);
        final Path classes = Files.createDirectories(work.resolve("classes"));
        final List<String> options = List.of("-d", classes.toString());

        assertCleanRun(compile(sources, options), "first");
        assertCleanRun(compile(sources, options), "second, nothing changed");
    }

    @Test
    void againAfterOnlyTheClassesWereDeleted(@TempDir final Path work) throws Exception {
        final List<Path> sources = writeSources(work);
        final Path generated = Files.createDirectories(work.resolve("generated"));
        final Path classes = work.resolve("classes");
        final List<String> options = List.of("-s", generated.toString(), "-d", classes.toString());
        Files.createDirectories(classes);
        assertCleanRun(compile(sources, options), "first");

        deleteTree(classes);
        Files.createDirectories(classes);

        assertCleanRun(compile(sources, options), "second, classes deleted");
        assertThat(classes.resolve("probe/HelloCodec.class")).exists();
    }

    @Test
    void againWithTheGeneratedFilesHandedToTheCompilerAsSources(@TempDir final Path work) throws Exception {
        final List<Path> sources = writeSources(work);
        final Path generated = Files.createDirectories(work.resolve("generated"));
        final Path classes = Files.createDirectories(work.resolve("classes"));
        final List<String> options = List.of("-s", generated.toString(), "-d", classes.toString());
        assertCleanRun(compile(sources, options), "first");

        final List<Path> withGenerated = new ArrayList<>(sources);
        withGenerated.add(generated.resolve("probe/HelloCodec.java"));

        assertCleanRun(compile(withGenerated, options),
                "second, with the generated codec among the sources, which must not be written a second time");
    }

    private static void assertCleanRun(final Run run, final String which) {
        assertThat(run.problems()).as(which + " compilation: no error").isEmpty();
        assertThat(run.succeeded()).as(which + " compilation").isTrue();
    }

    private static List<Path> writeSources(final Path work) throws IOException {
        final Path directory = Files.createDirectories(work.resolve("src/probe"));
        return List.of(
                Files.writeString(directory.resolve("Hello.java"), HELLO, StandardCharsets.UTF_8),
                Files.writeString(directory.resolve("Table.java"), TABLE, StandardCharsets.UTF_8));
    }

    private static Run compile(final List<Path> sources, final List<String> outputs) throws IOException {
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        try (StandardJavaFileManager manager =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            final List<String> options = new ArrayList<>(List.of(
                    "-Xlint:all",
                    "-classpath", System.getProperty("java.class.path")));
            options.addAll(outputs);
            final JavaCompiler.CompilationTask task = compiler.getTask(null, manager, diagnostics, options,
                    null, manager.getJavaFileObjectsFromPaths(sources));
            task.setProcessors(List.of(new PacketProcessor()));
            return new Run(task.call(), diagnostics.getDiagnostics());
        }
    }

    private static void deleteTree(final Path root) throws IOException {
        try (var paths = Files.walk(root)) {
            for (final Path path : paths.sorted(java.util.Comparator.reverseOrder()).toList()) {
                Files.delete(path);
            }
        }
    }
}
