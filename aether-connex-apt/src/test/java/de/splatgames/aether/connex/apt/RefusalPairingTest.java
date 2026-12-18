package de.splatgames.aether.connex.apt;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

// Nine tests in aether-connex-api compile a declaration this processor refuses and assert that javac
// accepts it. That assertion is true forever, because those harnesses pass -proc:none against a
// classpath holding the annotations alone and aether-connex-api reaching aether-connex-apt would be
// a dependency cycle Maven cannot build. What keeps the pair honest is that each side names the
// other by test method, and what keeps the naming honest is this scan: a rename on either side
// leaves a reference pointing at a method that no longer exists, and this fails rather than the
// pairing quietly retiring.
class RefusalPairingTest {

    private static final Pattern DECLARATION = Pattern.compile("(?m)^    void ([A-Za-z0-9]+)\\(");

    private static final Pattern REFERENCE_TO_APT =
            Pattern.compile("(PacketProcessor[A-Za-z0-9]*Test)#([A-Za-z0-9]+)");

    private static final Pattern REFERENCE_TO_API =
            Pattern.compile("(ComposedBoundTest|UnconstrainedCombinationsTest)#([A-Za-z0-9]+)");

    private static final List<String> API_TEST_FILES =
            List.of("ComposedBoundTest.java", "UnconstrainedCombinationsTest.java");

    private record Pair(String apiTest, String aptTest) implements Comparable<Pair> {

        @Override
        public int compareTo(final Pair other) {
            return this.toString().compareTo(other.toString());
        }

        @Override
        public String toString() {
            return this.apiTest + " <-> " + this.aptTest;
        }
    }

    @Test
    void everyApiTestNamingARefusalNamesAnAptTestThatExistsAndNamesItBack() throws IOException {
        final Set<Pair> fromApi = new TreeSet<>();
        for (final String file : API_TEST_FILES) {
            final String source = Files.readString(apiTest(file), StandardCharsets.UTF_8);
            final String simpleName = file.substring(0, file.length() - ".java".length());
            final Matcher matcher = REFERENCE_TO_APT.matcher(source);
            while (matcher.find()) {
                final String enclosing = enclosingDeclaration(source, matcher.start());
                assertThat(declarationsIn(source))
                        .as("a reference must sit inside a test method, so the pairing can name one")
                        .contains(enclosing);
                assertThat(declarationsIn(readAptTest(matcher.group(1))))
                        .as(simpleName + "#" + enclosing + " names " + matcher.group(1) + "#"
                                + matcher.group(2) + ", which does not exist")
                        .contains(matcher.group(2));
                fromApi.add(new Pair(simpleName + "#" + enclosing,
                        matcher.group(1) + "#" + matcher.group(2)));
            }
        }

        final Set<Pair> fromApt = new TreeSet<>();
        for (final Path file : aptTests()) {
            final String source = Files.readString(file, StandardCharsets.UTF_8);
            final String simpleName = file.getFileName().toString()
                    .replace(".java", "");
            final Matcher matcher = REFERENCE_TO_API.matcher(source);
            while (matcher.find()) {
                final String following = followingDeclaration(source, matcher.end());
                assertThat(declarationsIn(readApiTest(matcher.group(1))))
                        .as(simpleName + "#" + following + " names " + matcher.group(1) + "#"
                                + matcher.group(2) + ", which does not exist")
                        .contains(matcher.group(2));
                fromApt.add(new Pair(matcher.group(1) + "#" + matcher.group(2),
                        simpleName + "#" + following));
            }
        }

        assertThat(fromApi)
                .as("the nine declarations aether-connex-api compiles without a processor each have "
                        + "a test here that meets the same declaration with the processor running")
                .hasSizeGreaterThanOrEqualTo(9);
        assertThat(fromApt)
                .as("naming has to run both ways, or a rename on one side retires the pairing "
                        + "without a word")
                .isEqualTo(fromApi);
    }

    @Test
    void noApiTestPromisesARefusalWithoutNamingWhereItHappens() throws IOException {
        for (final String file : API_TEST_FILES) {
            assertThat(Files.readString(apiTest(file), StandardCharsets.UTF_8))
                    .as(file + " must not promise a refusal it cannot observe; a refusal is named by "
                            + "the test that performs it")
                    .doesNotContain("must be refused where the codec is generated");
        }
    }

    private static String enclosingDeclaration(final String source, final int at) {
        final Matcher matcher = DECLARATION.matcher(source);
        String enclosing = null;
        while (matcher.find() && matcher.start() < at) {
            enclosing = matcher.group(1);
        }
        assertThat(enclosing).isNotNull();
        return enclosing;
    }

    private static String followingDeclaration(final String source, final int at) {
        final Matcher matcher = DECLARATION.matcher(source);
        while (matcher.find()) {
            if (matcher.start() > at) {
                return matcher.group(1);
            }
        }
        throw new IllegalStateException("A reference in " + source.substring(0, 40)
                + " is followed by no test method.");
    }

    private static List<String> declarationsIn(final String source) {
        final List<String> names = new ArrayList<>();
        final Matcher matcher = DECLARATION.matcher(source);
        while (matcher.find()) {
            names.add(matcher.group(1));
        }
        return names;
    }

    private static String readAptTest(final String simpleName) throws IOException {
        return Files.readString(aptTest(simpleName + ".java"), StandardCharsets.UTF_8);
    }

    private static String readApiTest(final String simpleName) throws IOException {
        return Files.readString(apiTest(simpleName + ".java"), StandardCharsets.UTF_8);
    }

    private static Path apiTest(final String fileName) {
        return RepositoryRoot.path().resolve("aether-connex-api/src/test/java/de/splatgames/aether/connex/"
                + "api/annotation").resolve(fileName);
    }

    private static Path aptTest(final String fileName) {
        return aptTestDirectory().resolve(fileName);
    }

    private static Path aptTestDirectory() {
        return RepositoryRoot.path().resolve("aether-connex-apt/src/test/java/de/splatgames/aether/connex/"
                + "apt");
    }

    // This file is skipped because it carries both patterns as literals; scanning itself would pair
    // a regular expression with a method that is not a probe of anything.
    private static List<Path> aptTests() throws IOException {
        try (Stream<Path> files = Files.list(aptTestDirectory())) {
            return files.filter(file -> file.getFileName().toString().endsWith(".java"))
                    .filter(file -> !file.getFileName().toString().equals("RefusalPairingTest.java"))
                    .sorted()
                    .toList();
        }
    }

}
