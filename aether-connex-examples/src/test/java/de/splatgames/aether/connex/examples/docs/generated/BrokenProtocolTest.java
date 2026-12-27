package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.diagnostic.ProtocolDefinitionException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

class BrokenProtocolTest {

    private static final String PACKAGE = BrokenProtocolTest.class.getPackageName();

    private static final Path SOURCES = Stream.of("src/test/java", "aether-connex-examples/src/test/java")
            .map(Path::of).filter(Files::isDirectory).findFirst().orElseThrow().resolve(PACKAGE.replace('.', '/'));

    /**
     * Compiles the package under the short name that the page uses, because a message names the first line outside of
     * the package of the framework, and this package is inside of it.
     */
    @Test
    void theMessageNamesEveryMistakeAndItsLine(@TempDir final Path work) throws Exception {
        final Path classes = Files.createDirectories(work.resolve("classes"));
        final List<String> arguments = new ArrayList<>(List.of("-proc:full", "-d", classes.toString(),
                "-cp", System.getProperty("java.class.path")));
        for (final String name : List.of("Reading", "StationStatus", "ReadingBatch", "Power", "ReportingListener",
                "BrokenProtocol")) {
            final Path copy = work.resolve(name + ".java");
            Files.writeString(copy, Files.readString(SOURCES.resolve(name + ".java"))
                    .replace(PACKAGE, "com.example.station"));
            arguments.add(copy.toString());
        }
        assertThat(ToolProvider.getSystemJavaCompiler().run(null, null, null, arguments.toArray(String[]::new)))
                .isZero();

        try (URLClassLoader loader = new URLClassLoader(new URL[] {classes.toUri().toURL()})) {
            final Method create = loader.loadClass("com.example.station.BrokenProtocol").getDeclaredMethod("create");
            create.setAccessible(true);
            final InvocationTargetException failure =
                    catchThrowableOfType(InvocationTargetException.class, () -> create.invoke(null));
            assertThat(failure.getCause()).isInstanceOf(ProtocolDefinitionException.class);
            assertThat(failure.getCause().getMessage().lines()).containsExactlyElementsOf(
                    Outputs.read("broken-protocol-message.txt").lines().toList());
        }
    }
}
