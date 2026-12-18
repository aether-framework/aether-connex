package de.splatgames.aether.connex.examples.snippet;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.CodeSource;
import java.util.List;
import java.util.stream.Stream;

// The module's own main sources are located from where this class was loaded rather than from the
// working directory, which Surefire happens to set to the module root and an IDE run from anywhere
// else does not.
final class ExampleSources {

    private static final String PACKAGE_PATH = "de/splatgames/aether/connex/examples";

    private ExampleSources() {
    }

    static @NotNull Path moduleRoot() throws URISyntaxException {
        final CodeSource codeSource = ExampleSources.class.getProtectionDomain().getCodeSource();
        if (codeSource == null) {
            throw new IllegalStateException("This class must have been loaded from a location on disk.");
        }
        // .../aether-connex-examples/target/test-classes -> .../aether-connex-examples
        return Path.of(codeSource.getLocation().toURI()).getParent().getParent();
    }

    static @NotNull Path mainSources() throws URISyntaxException {
        return moduleRoot().resolve("src/main/java").resolve(PACKAGE_PATH);
    }

    static @NotNull List<Path> filesUnderMainSources() throws URISyntaxException, IOException {
        try (Stream<Path> files = Files.walk(mainSources())) {
            return files.filter(Files::isRegularFile)
                    .filter(file -> file.getFileName().toString().endsWith(".java"))
                    .sorted()
                    .toList();
        }
    }

    static @NotNull List<Path> documentedTypeSources() throws URISyntaxException, IOException {
        return filesUnderMainSources().stream()
                .filter(file -> !file.getFileName().toString().equals("package-info.java"))
                .toList();
    }

    static @NotNull String read(final @NotNull Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (final IOException cause) {
            throw new UncheckedIOException(cause);
        }
    }
}
