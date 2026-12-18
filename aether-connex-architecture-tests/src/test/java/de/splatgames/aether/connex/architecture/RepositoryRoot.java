package de.splatgames.aether.connex.architecture;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * Locates the root of this repository's Maven reactor, verified rather than assumed.
 *
 * <p>Maven publishes {@code maven.multiModuleProjectDirectory} for exactly this purpose, but this
 * repository carries no {@code .mvn} directory and without one Maven falls back to the working
 * directory: {@code mvn test} run from inside a submodule then hands every check a tree holding one
 * {@code pom.xml}, and each walks it and reports green.
 *
 * <p>So this walks upward until it finds a {@code pom.xml} that is unmistakably this repository's
 * aggregator - the {@code aether-connex} artifact id, {@code pom} packaging, a {@code <modules>}
 * list - and continues past a submodule's own.
 */
final class RepositoryRoot {

    private static final String AGGREGATOR_ARTIFACT_ID_MARKER = "<artifactId>aether-connex</artifactId>";
    private static final String PACKAGING_POM_MARKER = "<packaging>pom</packaging>";
    private static final String MODULES_MARKER = "<modules>";

    private RepositoryRoot() {
    }

    static @NotNull Path path() {
        final Path start = Paths.get(
                        System.getProperty("maven.multiModuleProjectDirectory", System.getProperty("user.dir")))
                .toAbsolutePath()
                .normalize();

        Path candidate = start;
        while (candidate != null) {
            if (isAggregatorRoot(candidate)) {
                return candidate;
            }
            candidate = candidate.getParent();
        }

        throw new IllegalStateException(
                "Could not locate the aether-connex aggregator pom.xml above " + start
                        + ". This check must run inside a checkout of the aether-connex repository.");
    }

    private static boolean isAggregatorRoot(final @NotNull Path directory) {
        final Path pom = directory.resolve("pom.xml");
        if (!Files.isRegularFile(pom)) {
            return false;
        }
        final String content;
        try {
            content = Files.readString(pom, StandardCharsets.UTF_8);
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to read " + pom, e);
        }
        return content.contains(AGGREGATOR_ARTIFACT_ID_MARKER)
                && content.contains(PACKAGING_POM_MARKER)
                && content.contains(MODULES_MARKER);
    }
}
