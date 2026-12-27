package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.apt.PacketProcessor;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import javax.tools.JavaCompiler;
import javax.tools.StandardJavaFileManager;
import javax.tools.StandardLocation;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class GeneratedSourceTest {

    private static final Path SOURCES = Stream.of("src/test/java", "aether-connex-examples/src/test/java")
            .map(Path::of).filter(Files::isDirectory).findFirst().orElseThrow();

    @Test
    void theGeneratedFilesAreTheOnesThePagesShow(@TempDir final Path work) throws Exception {
        final Path folder = SOURCES.resolve(GeneratedSourceTest.class.getPackageName().replace('.', '/'));
        final JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        try (StandardJavaFileManager files = compiler.getStandardFileManager(null, null, StandardCharsets.UTF_8)) {
            files.setLocationFromPaths(StandardLocation.SOURCE_OUTPUT, List.of(work));
            final JavaCompiler.CompilationTask task = compiler.getTask(null, files, null,
                    List.of("-proc:only", "-classpath", System.getProperty("java.class.path")), null,
                    files.getJavaFileObjects(folder.resolve("Reading.java"), folder.resolve("ReportingListener.java"),
                            folder.resolve("StationStatus.java"), folder.resolve("ReadingBatch.java"),
                            folder.resolve("Power.java")));
            task.setProcessors(List.of(new PacketProcessor()));
            assertThat(task.call()).isTrue();
        }
        final Path generated = work.resolve(GeneratedSourceTest.class.getPackageName().replace('.', '/'));
        assertThat(shown(generated.resolve("ReadingCodec.java"))).isEqualTo(Outputs.read("ReadingCodec.generated.txt"));
    }

    /** The generated class without comments and imports, with the short package name that the page uses. */
    private static String shown(final Path file) throws Exception {
        final String source = Files.readString(file)
                .replace(GeneratedSourceTest.class.getPackageName(), "com.example.station");
        return source.substring(source.indexOf("public final class"))
                .stripTrailing().replace("\n", System.lineSeparator());
    }

    @Test
    void theTableTakesTheGeneratedCodecs() {
        final Protocol protocol = ReportingProtocol.create();
        assertThat(protocol.registrations()).hasSize(3);
        assertThat(StatusProtocol.create().registrations()).hasSize(1);
    }
}
