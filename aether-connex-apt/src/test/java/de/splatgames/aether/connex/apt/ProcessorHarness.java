package de.splatgames.aether.connex.apt;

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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// The compiler is driven in process, the way aether-connex-api's own annotation tests drive it, with
// one difference that is the whole point of this module's tests: setProcessors hands javac the real
// PacketProcessor instead of "-proc:none". Nothing about the processor is stubbed, and every refusal
// asserted here is a compilation that actually failed.
final class ProcessorHarness {

    static final String PROBE_PACKAGE = "probe";

    private ProcessorHarness() {
    }

    record Source(String fileName, String text) {
    }

    record Compilation(boolean succeeded,
                       List<Diagnostic<? extends JavaFileObject>> diagnostics,
                       Path generatedSources,
                       Path classes) {

        List<Diagnostic<? extends JavaFileObject>> errors() {
            return this.diagnostics.stream()
                    .filter(diagnostic -> diagnostic.getKind() == Diagnostic.Kind.ERROR)
                    .toList();
        }

        List<String> errorMessages() {
            return errors().stream().map(diagnostic -> diagnostic.getMessage(null)).toList();
        }

        Path generatedFile(final String simpleName) {
            return generatedFile(PROBE_PACKAGE, simpleName);
        }

        Path generatedFile(final String packageName, final String simpleName) {
            final Path directory = packageName.isEmpty()
                    ? this.generatedSources
                    : this.generatedSources.resolve(packageName);
            return directory.resolve(simpleName + ".java");
        }
    }

    static Compilation compile(final Path work, final Source... sources) throws IOException {
        return compile(work, "sources", sources);
    }

    static Compilation compile(final Path work, final String sourceDirectory, final Source... sources)
            throws IOException {
        return compile(work, sourceDirectory, List.of(), sources);
    }

    static Compilation compile(final Path work, final String sourceDirectory,
                               final List<String> extraOptions, final Source... sources)
            throws IOException {
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler)
                .as("these checks need a JDK, because what is under test is what javac does once the "
                        + "processor has spoken")
                .isNotNull();

        final Path root = Files.createDirectories(work.resolve(sourceDirectory));
        final List<Path> files = new ArrayList<>(sources.length);
        for (final Source source : sources) {
            files.add(Files.writeString(root.resolve(source.fileName()), source.text(),
                    StandardCharsets.UTF_8));
        }
        final Path generated = Files.createDirectories(work.resolve("generated-sources"));
        final Path classes = Files.createDirectories(work.resolve("classes"));
        final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        try (StandardJavaFileManager manager =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            final List<String> options = new ArrayList<>(List.of(
                    "-classpath", System.getProperty("java.class.path"),
                    "-s", generated.toString(),
                    "-d", classes.toString()));
            options.addAll(extraOptions);
            final JavaCompiler.CompilationTask task = compiler.getTask(
                    null, manager, diagnostics, options, null, manager.getJavaFileObjectsFromPaths(files));
            task.setProcessors(List.of(new PacketProcessor()));
            final boolean succeeded = task.call();
            return new Compilation(succeeded, diagnostics.getDiagnostics(), generated, classes);
        }
    }

    static Compilation compileWithoutTheProcessor(final Path work, final Path... files)
            throws IOException {
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        final Path classes = Files.createDirectories(work.resolve("second-pass-classes"));
        final DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();

        try (StandardJavaFileManager manager =
                     compiler.getStandardFileManager(diagnostics, null, StandardCharsets.UTF_8)) {
            final List<String> options = List.of(
                    "-proc:none",
                    "-classpath", System.getProperty("java.class.path"),
                    "-d", classes.toString());
            final boolean succeeded = compiler.getTask(null, manager, diagnostics, options, null,
                    manager.getJavaFileObjectsFromPaths(List.of(files))).call();
            return new Compilation(succeeded, diagnostics.getDiagnostics(), classes, classes);
        }
    }

    static Source packet(final String components) {
        return packet("Probe", components, "");
    }

    static Source packet(final String simpleName, final String components, final String writeBody) {
        return new Source(simpleName + ".java", """
                package %s;

                import de.splatgames.aether.connex.api.annotation.Element;
                import de.splatgames.aether.connex.api.annotation.PacketType;
                import de.splatgames.aether.connex.api.annotation.Wire;
                import de.splatgames.aether.connex.api.buffer.PacketBuffer;
                import de.splatgames.aether.connex.api.packet.Packet;
                import de.splatgames.aether.connex.api.packet.PacketListener;
                import de.splatgames.aether.connex.api.protocol.PacketDirection;
                import java.util.List;

                @PacketType(phase = "login", direction = PacketDirection.TO_ACCEPTOR)
                public record %s(%s) implements Packet<%s.Listener> {

                    public interface Listener extends PacketListener {
                    }

                    @Override
                    public void write(final PacketBuffer buffer) {
                %s
                    }

                    @Override
                    public void handle(final Listener listener) {
                    }
                }
                """.formatted(PROBE_PACKAGE, simpleName, components, simpleName, writeBody));
    }

    static int lineOf(final Source source, final String fragment) {
        final String[] lines = source.text().split("\n", -1);
        for (int index = 0; index < lines.length; index++) {
            if (lines[index].contains(fragment)) {
                return index + 1;
            }
        }
        throw new IllegalArgumentException("The probe does not contain " + fragment + ".");
    }

    static List<String> generatedFileNames(final Path generatedSources) throws IOException {
        try (Stream<Path> files = Files.walk(generatedSources)) {
            return files.filter(Files::isRegularFile)
                    .map(file -> file.getFileName().toString())
                    .sorted()
                    .toList();
        }
    }
}
