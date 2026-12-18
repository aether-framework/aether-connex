package de.splatgames.aether.connex.apt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashSet;
import java.util.Set;

public final class RepositoryRoot {

    private RepositoryRoot() {
    }

    // Walked rather than configured, because a test that took the root from a property would pass
    // against whatever the property happened to point at. Both module directories are required, so
    // a checkout nested inside another repository cannot answer with the outer one.
    public static Path path() {
        Path candidate = Path.of("").toAbsolutePath();
        final Set<Path> seen = new LinkedHashSet<>();
        while (candidate != null && seen.add(candidate)) {
            if (Files.isDirectory(candidate.resolve("aether-connex-api"))
                    && Files.isDirectory(candidate.resolve("aether-connex-apt"))) {
                return candidate;
            }
            candidate = candidate.getParent();
        }
        throw new UncheckedIOException(new IOException(
                "No repository root above " + Path.of("").toAbsolutePath() + " holds both modules."));
    }
}
