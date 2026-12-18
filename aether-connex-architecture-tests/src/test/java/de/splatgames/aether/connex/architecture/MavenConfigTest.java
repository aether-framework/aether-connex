package de.splatgames.aether.connex.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

// Maven reads .mvn/maven.config before it reads a pom, and applies every argument in it to every
// invocation in the checkout - a contributor's, and CI's. A single line there turns a gate off for
// the whole repository, and no pom says so, no enforcer rule sees it, and every gate this project
// has still reports success because it was never asked to run.
//
// The repository has no .mvn directory today, so this check is prospective: what it protects is the
// day somebody adds one. That is also why the assertion is on the file's content rather than on the
// directory's absence - a .mvn directory has legitimate uses (a jvm.config raising the heap, an
// extensions.xml), and refusing the directory outright would refuse those too.
//
// What it cannot see is a property passed on a command line, or one in the user's own settings.xml
// outside the checkout. Those are not the repository's to police; a committed file is.
class MavenConfigTest {

    private static final Path CONFIGURATION_DIRECTORY = RepositoryRoot.path().resolve(".mvn");

    // Each of these is a spelling that turns a gate off. enforcer.skip and the skipRules pair were
    // measured on 2026-09-09 against maven-enforcer-plugin 3.6.3 to let a banned dependency through;
    // maven.enforcer.skip and enforcer.fail were measured too and do not, so they are not here.
    private static final Set<String> GATE_DISABLING_PROPERTIES = Set.of(
            "enforcer.skip",
            "enforcer.skipRules",
            "enforcer.failIfNoRules",
            "checkstyle.skip",
            "maven.javadoc.skip",
            "skipTests",
            "maven.test.skip");

    @Test
    void noCommittedMavenConfigurationTurnsAGateOffForEveryBuildInThisCheckout() {
        assertThat(gateDisablingLinesInTheConfigurationDirectory())
                .as("a line in .mvn applies to every Maven invocation in this checkout, including "
                        + "the one CI makes, and it is read before any pom - so a gate switched off "
                        + "there is switched off everywhere, and every gate still reports success "
                        + "because it was never asked to run. If one of these is genuinely wanted, "
                        + "it belongs on the command line of whoever wants it, not in a file that "
                        + "decides for everybody")
                .isEmpty();
    }

    @Test
    void theCheckReadsTheConfigurationDirectoryRatherThanAssumingItIsAbsent() {
        assertThat(CONFIGURATION_DIRECTORY.getParent())
                .as("this is the previous test's control: it passes vacuously while no .mvn "
                        + "directory exists, so what has to be pinned is that it looks in the right "
                        + "place - the repository root, found the same way every other check in "
                        + "this module finds it")
                .isDirectory()
                .isEqualTo(RepositoryRoot.path());
    }

    private static Set<String> gateDisablingLinesInTheConfigurationDirectory() {
        final Set<String> offending = new TreeSet<>();
        if (!Files.isDirectory(CONFIGURATION_DIRECTORY)) {
            return offending;
        }
        try (var entries = Files.list(CONFIGURATION_DIRECTORY)) {
            for (final Path file : entries.filter(Files::isRegularFile).toList()) {
                for (final String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
                    namePropertyIfItDisablesAGate(file, line, offending);
                }
            }
        } catch (final IOException e) {
            throw new UncheckedIOException("Failed to read " + CONFIGURATION_DIRECTORY, e);
        }
        return offending;
    }

    private static void namePropertyIfItDisablesAGate(final Path file,
                                                      final String line,
                                                      final Set<String> offending) {
        final String trimmed = line.trim();
        if (trimmed.isEmpty() || trimmed.startsWith("#")) {
            return;
        }
        for (final String property : GATE_DISABLING_PROPERTIES) {
            // -Dname, -Dname=value and --define name are all the same instruction to Maven, so the
            // name is matched wherever it appears on the line rather than only after a -D.
            if (trimmed.toLowerCase(Locale.ROOT).contains(property.toLowerCase(Locale.ROOT))) {
                offending.add(file.getFileName() + ": " + trimmed);
            }
        }
    }

    @Test
    void aGateDisablingLineIsRecognizedWhicheverWayMavenAcceptsItBeingWritten() {
        final List<String> spellings = List.of(
                "-Denforcer.skip=true",
                "-Dcheckstyle.skip",
                "--define maven.test.skip=true",
                "  -DskipTests  ");
        final Set<String> found = new TreeSet<>();
        for (final String spelling : spellings) {
            namePropertyIfItDisablesAGate(Path.of("maven.config"), spelling, found);
        }
        assertThat(found)
                .as("the test above can only fail if this reader recognizes a line, and no such "
                        + "line exists in the tree to prove it does; this drives the reader "
                        + "directly, so a reader that recognized nothing would fail here rather "
                        + "than leave the check above passing over a file it could not read")
                .hasSize(spellings.size());
    }
}
