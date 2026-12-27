package de.splatgames.aether.connex.examples.docs.schema;

import de.splatgames.aether.connex.api.codec.Codec;
import de.splatgames.aether.connex.api.packet.Packet;
import de.splatgames.aether.connex.testkit.codec.CodecProperties;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SchemaCompilerTest {

    private static final String PACKAGE = SchemaCompilerTest.class.getPackageName();

    private static final Path SOURCES = Stream.of("src/test/java", "aether-connex-examples/src/test/java")
            .map(Path::of).filter(Files::isDirectory).findFirst().orElseThrow()
            .resolve(PACKAGE.replace('.', '/')).toAbsolutePath();

    @TempDir
    private Path work;

    @Test
    void theProgramWritesCodecsThatFitTheRecords() throws Exception {
        schemaFile(resource("station.connex"));
        assertThat(runTheProgram()).isEmpty();
        final Path generated = this.work.resolve("generated/com/example/station");
        try (Stream<Path> files = Files.list(generated)) {
            assertThat(files.map(file -> file.getFileName().toString()))
                    .containsExactlyInAnyOrder("ReadingCodec.java", "StationStatusCodec.java",
                            "ReadingBatchCodec.java");
        }

        try (URLClassLoader classes = compileWithTheRecords(generated)) {
            final Constructor<?> reading = classes.loadClass("com.example.station.Reading")
                    .getConstructor(int.class, int.class);
            CodecProperties.checkAll(codecOf(classes, "Reading"), random -> {
                try {
                    return (Packet<?>) reading.newInstance(random.nextInt(100_000), random.nextInt(-500, 500));
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            });
        }
    }

    @Test
    void theProgramNamesTheLineOfAMistake() throws Exception {
        schemaFile(resource("station.connex").replace("number VAR_INT", "number VAR_INTT"));
        assertThat(runTheProgram()).isEqualTo(resource("broken/message.txt"));
        assertThat(this.work.resolve("generated")).doesNotExist();
    }

    /** The complete file on the page is the class of this package without its package line. */
    @Test
    void theCompleteProgramIsTheOneInParts() throws Exception {
        final String source = Files.readString(SOURCES.resolve("SchemaCompiler.java")).replace("\r\n", "\n");
        assertThat(source.lines().filter(line -> !line.strip().startsWith("// @")).skip(2).toList())
                .isEqualTo(resource("SchemaCompiler.java").lines().toList());
    }

    /** Runs the program as a build does, and returns what it prints. */
    private String runTheProgram() throws Exception {
        final Path program = this.work.resolve("src/build/SchemaCompiler.java");
        Files.createDirectories(program.getParent());
        Files.writeString(program, resource("SchemaCompiler.java"));
        final Path output = this.work.resolve("output.txt");
        final Process process = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", absoluteClassPath(), "src/build/SchemaCompiler.java",
                "generated", "src/main/connex/station.connex")
                .directory(this.work.toFile()).redirectErrorStream(true).redirectOutput(output.toFile()).start();
        assertThat(process.waitFor(60, TimeUnit.SECONDS)).isTrue();
        final String text = Files.readString(output).strip().replace("\r\n", "\n");
        assertThat(process.exitValue()).isEqualTo(text.isEmpty() ? 0 : 1);
        return text;
    }

    private static String absoluteClassPath() {
        return String.join(File.pathSeparator, Stream.of(
                System.getProperty("java.class.path").split(File.pathSeparator))
                .map(entry -> Path.of(entry).toAbsolutePath().toString()).toList());
    }

    /** Compiles the records of this package under the short package name of the pages. */
    private URLClassLoader compileWithTheRecords(final Path generated) throws IOException {
        final List<String> arguments = new ArrayList<>(List.of("-proc:none", "-d",
                this.work.resolve("classes").toString(), "-cp", System.getProperty("java.class.path")));
        for (final String name : List.of("Reading", "StationStatus", "ReadingBatch", "Power", "StationListener")) {
            final Path copy = this.work.resolve("records/" + name + ".java");
            Files.createDirectories(copy.getParent());
            Files.writeString(copy, Files.readString(SOURCES.resolve(name + ".java"))
                    .replace(PACKAGE, "com.example.station"));
            arguments.add(copy.toString());
            final Path codec = generated.resolve(name + "Codec.java");
            if (Files.exists(codec)) {
                arguments.add(codec.toString());
            }
        }
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)))
                .isZero();
        return new URLClassLoader(new URL[] {this.work.resolve("classes").toUri().toURL()});
    }

    @SuppressWarnings("unchecked")
    private static Codec<Packet<?>> codecOf(final ClassLoader classes, final String packet)
            throws ReflectiveOperationException {
        return (Codec<Packet<?>>) classes.loadClass("com.example.station." + packet + "Codec")
                .getMethod("codec").invoke(null);
    }

    private void schemaFile(final String text) throws IOException {
        final Path file = this.work.resolve("src/main/connex/station.connex");
        Files.createDirectories(file.getParent());
        Files.writeString(file, text + "\n");
    }

    private static String resource(final String name) throws IOException {
        try (InputStream in = SchemaCompilerTest.class.getResourceAsStream(name)) {
            if (in == null) {
                throw new IOException("There is no file " + name + ".");
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).strip().replace("\r\n", "\n");
        }
    }
}
