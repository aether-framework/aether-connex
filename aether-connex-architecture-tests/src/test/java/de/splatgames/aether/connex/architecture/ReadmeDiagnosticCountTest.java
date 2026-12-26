package de.splatgames.aether.connex.architecture;

import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

// The README states how many codes the catalog holds. A number in prose drifts the moment a code is
// added, so this compares it with the catalog itself: the public static final DiagnosticCode fields
// of Diagnostics, each with its own number. A search of the source for "new DiagnosticCode(" counts
// one more, because the catalog's own JavaDoc shows such a line in a sample.
class ReadmeDiagnosticCountTest {

    private static final Pattern COUNT = Pattern.compile("(\\d+) numbered `AC####` diagnostics");

    @Test
    void theNumberOfCodesInTheReadmeIsTheNumberOfCodesInTheCatalog() throws IOException {
        final String readme = Files.readString(RepositoryRoot.path().resolve("README.md"), StandardCharsets.UTF_8);

        assertThat(countsStatedIn(readme))
                .as("the README states the size of the catalog once, as \"N numbered `AC####` diagnostics\", "
                        + "and N is the number of codes Diagnostics declares")
                .containsExactly(codesDeclaredIn(Diagnostics.class));
    }

    @Test
    void theCountReadsTheNumberInFrontOfTheSentenceAndNothingElse() {
        assertThat(countsStatedIn("- 12 numbered `AC####` diagnostics, and 75 codes elsewhere."))
                .containsExactly(12);
        assertThat(countsStatedIn("Numbered `AC####` diagnostics without a number.")).isEmpty();
    }

    @Test
    void theCatalogCountSeesEveryCodeOnceAndNoOtherField() {
        assertThat(codesDeclaredIn(FixtureCatalog.class)).isEqualTo(2);
    }

    @Test
    void theCatalogCountIsTheNumberOfDistinctNumbers() {
        // The two numbers would be different if the catalog spent one number twice; another test
        // refuses that, and this one would then say the README is wrong rather than pass on it.
        final Set<Integer> numbers = new HashSet<>();
        for (final DiagnosticCode code : codesOf(Diagnostics.class)) {
            numbers.add(code.number());
        }
        assertThat(numbers).hasSize(codesDeclaredIn(Diagnostics.class));
    }

    private static @NotNull List<Integer> countsStatedIn(final @NotNull String text) {
        final List<Integer> counts = new ArrayList<>();
        final Matcher matcher = COUNT.matcher(text);
        while (matcher.find()) {
            counts.add(Integer.parseInt(matcher.group(1)));
        }
        return counts;
    }

    private static int codesDeclaredIn(final @NotNull Class<?> catalog) {
        return codesOf(catalog).size();
    }

    private static @NotNull List<DiagnosticCode> codesOf(final @NotNull Class<?> catalog) {
        final List<DiagnosticCode> codes = new ArrayList<>();
        for (final Field field : catalog.getDeclaredFields()) {
            final int modifiers = field.getModifiers();
            if (Modifier.isPublic(modifiers) && Modifier.isStatic(modifiers) && Modifier.isFinal(modifiers)
                    && field.getType() == DiagnosticCode.class) {
                try {
                    codes.add((DiagnosticCode) field.get(null));
                } catch (final IllegalAccessException unreadable) {
                    throw new AssertionError("a public field of " + catalog.getName() + " could not be read",
                            unreadable);
                }
            }
        }
        return codes;
    }

    static final class FixtureCatalog {

        public static final DiagnosticCode FIRST = new DiagnosticCode(9001);

        public static final DiagnosticCode SECOND = new DiagnosticCode(9002);

        public static final int NOT_A_CODE = 9003;

        static final DiagnosticCode NOT_PUBLIC = new DiagnosticCode(9004);

        private FixtureCatalog() {
        }
    }
}
