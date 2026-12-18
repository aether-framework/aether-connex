package de.splatgames.aether.connex.codec;

import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FilenameFilter;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What actually ends up inside {@code aether-connex-api}'s property-harness test-jar, checked by
 * opening the artifact this module depends on rather than trusted to the glob that builds it.
 *
 * <p>A package-only include would ship {@code GeneratorsTest} and {@code PropertyRunnerTest} too:
 * JUnit- and AssertJ-shaped classes a consumer could never load, since neither dependency is
 * transitive for a caller that only wants the generators. Asserting on the jar's entry names is what
 * makes a widened filter fail a build rather than a review.
 *
 * <p>The jar is found on disk rather than through the classpath, because a reactor build resolves a
 * same-session dependency to the upstream module's raw output directory, which would make the result
 * depend on whether {@code aether-connex-api} had already been installed.
 */
class PropertyHarnessTestJarTest {

    private static final String PACKAGE_PREFIX = "de/splatgames/aether/connex/api/properties/";

    @Test
    void theTestJarCarriesTheHarnessAndNoTestClass() throws Exception {
        final List<String> classEntries = classEntriesOfHarnessJar();

        assertThat(classEntries)
                .as("the harness test-jar has at least the harness classes in it")
                .isNotEmpty();
        assertThat(classEntries)
                .as("no class whose simple name ends in Test, or an anonymous class inside one, ships in the jar")
                .noneMatch(PropertyHarnessTestJarTest::isATestClassOrInnerClassOfOne);
    }

    @Test
    void theTestJarStillCarriesTheHarnessItselfSoTheExcludeDidNotOvershoot() throws Exception {
        final List<String> classEntries = classEntriesOfHarnessJar();

        assertThat(classEntries)
                .as("the harness classes this module's property tests actually call are still packaged")
                .contains(PACKAGE_PREFIX + "Generator.class", PACKAGE_PREFIX + "Generators.class",
                        PACKAGE_PREFIX + "PropertyRunner.class", PACKAGE_PREFIX + "Property.class",
                        PACKAGE_PREFIX + "Falsification.class");
    }

    private static boolean isATestClassOrInnerClassOfOne(final String entryName) {
        final String simpleName = simpleClassName(entryName);
        final String outerName = simpleName.contains("$") ? simpleName.substring(0, simpleName.indexOf('$'))
                : simpleName;
        return outerName.endsWith("Test");
    }

    private static List<String> classEntriesOfHarnessJar() throws Exception {
        final File jarFile = harnessTestJarFile();
        final List<String> entries = new ArrayList<>();
        try (JarFile jar = new JarFile(jarFile)) {
            final Enumeration<JarEntry> jarEntries = jar.entries();
            while (jarEntries.hasMoreElements()) {
                final JarEntry entry = jarEntries.nextElement();
                if (!entry.isDirectory() && entry.getName().endsWith(".class")) {
                    entries.add(entry.getName());
                }
            }
        }
        return entries;
    }

    /**
     * Next to this module rather than on the classpath, for the reason given on this class.
     */
    private static File harnessTestJarFile() {
        final File apiTargetDirectory = new File(new File(System.getProperty("user.dir")).getParentFile(),
                "aether-connex-api" + File.separator + "target");
        final FilenameFilter isTheHarnessTestJar =
                (directory, name) -> name.startsWith("aether-connex-api-") && name.endsWith("-tests.jar");
        final File[] matches = apiTargetDirectory.listFiles(isTheHarnessTestJar);

        assertThat(matches)
                .as("aether-connex-api-*-tests.jar under %s - run this module's build after aether-connex-api's "
                        + "package phase, which is what the reactor order already guarantees", apiTargetDirectory)
                .isNotNull()
                .hasSize(1);
        return matches[0];
    }

    private static String simpleClassName(final String entryName) {
        final String withoutPrefix = entryName.substring(entryName.lastIndexOf('/') + 1);
        return withoutPrefix.substring(0, withoutPrefix.length() - ".class".length());
    }
}
