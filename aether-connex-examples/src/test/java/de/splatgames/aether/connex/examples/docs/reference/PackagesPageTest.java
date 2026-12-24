package de.splatgames.aether.connex.examples.docs.reference;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Compares the page "Packages for imports" with the imports of all documentation samples.
 *
 * <p>The page must name every class that a sample region uses, with its package, and the exceptions that other pages
 * name in their text, and no other class. If the test
 * fails, run {@code python3 build-config/docsite/gen-packages.py} and commit the page.</p>
 */
class PackagesPageTest {

    private static final String PAGE = "docs/topics/reference/packages-for-imports.topic";
    private static final String CURE =
            PAGE + " is out of date, run: python3 build-config/docsite/gen-packages.py";
    private static final String PREFIX = "de.splatgames.aether.";
    private static final String LIBRARY = "de.splatgames.aether.connex.";
    private static final List<String> SAMPLES = List.of(
            "aether-connex-examples/src/test/java/de/splatgames/aether/connex/examples/docs",
            "aether-connex-migration-datafixers/src/test/java/de/splatgames/aether/connex/migration/datafixers/docs");

    /** Exceptions that pages explain in their text; gen-packages.py has the same list. */
    private static final Map<String, List<String>> NAMED_ON_PAGES = Map.of(
            "connex.api.diagnostic", List.of("PhaseBoundaryRefusedException", "ProtocolDefinitionException"),
            "connex.migration", List.of("MigrationDirectionRefusedException"));

    private static final Pattern REGION = Pattern.compile(
            "^\\s*// @start region=\"[^\"]+\"\\s*$(.*?)^\\s*// @end", Pattern.MULTILINE | Pattern.DOTALL);
    private static final Pattern IMPORT = Pattern.compile(
            "^\\s*import (?:static )?((?:[a-z][\\w]*\\.)+)([A-Z]\\w*)(?:\\.([\\w.]+))?;", Pattern.MULTILINE);
    private static final Pattern ROW = Pattern.compile("<tr><td><code>([\\w.]+)</code></td>\\s*<td>(.*?)</td></tr>",
            Pattern.DOTALL);
    private static final Pattern CODE = Pattern.compile("<code>(\\w+)</code>");

    @Test
    void namesThePackageOfEveryClassInTheSamples() throws IOException {
        Path root = root();
        Map<String, TreeSet<String>> library = new TreeMap<>();
        Map<String, TreeSet<String>> others = new TreeMap<>();
        for (Path source : sources(root)) {
            collect(Files.readString(source), library, others);
        }
        assertThat(library).containsKeys("connex.api.packet", "connex.api.registry");
        NAMED_ON_PAGES.forEach((name, classes) ->
                library.computeIfAbsent(name, key -> new TreeSet<>()).addAll(classes));

        String page = Files.readString(root.resolve(PAGE));
        assertThat(rows(chapter(page, "library"))).as(CURE).isEqualTo(rows(library));
        assertThat(rows(chapter(page, "other-libraries"))).as(CURE).isEqualTo(rows(others));
    }

    private static void collect(String source, Map<String, TreeSet<String>> library,
                                Map<String, TreeSet<String>> others) {
        String shown = REGION.matcher(source).results().map(region -> region.group(1))
                .collect(Collectors.joining("\n"));
        String code = IMPORT.matcher(shown).replaceAll("");
        for (MatchResult found : IMPORT.matcher(source).results().toList()) {
            String name = found.group(3) == null ? found.group(2) : found.group(3);
            String packageName = found.group(1).substring(0, found.group(1).length() - 1);
            if (packageName.startsWith("java.") || packageName.startsWith("javax.")
                    || packageName.startsWith(LIBRARY + "examples")
                    || packageName.contains(".docs") || !uses(code, name)) {
                continue;
            }
            boolean own = found.group(1).startsWith(LIBRARY);
            (own ? library : others)
                    .computeIfAbsent(own ? packageName.substring(PREFIX.length()) : packageName, key -> new TreeSet<>())
                    .add(found.group(2));
        }
    }

    private static boolean uses(String code, String name) {
        return Pattern.compile("\\b" + Pattern.quote(name) + "\\b").matcher(code).find();
    }

    private static String rows(Map<String, TreeSet<String>> classes) {
        return classes.entrySet().stream()
                .map(row -> "<tr><td><code>" + row.getKey() + "</code></td><td>" + row.getValue().stream()
                        .map(name -> "<code>" + name + "</code>").collect(Collectors.joining(", ")) + "</td></tr>")
                .collect(Collectors.joining("\n"));
    }

    /** Reads the rows of the page back, so that line breaks in the topic do not matter. */
    private static String rows(String chapter) {
        Map<String, TreeSet<String>> classes = new TreeMap<>();
        Matcher row = ROW.matcher(chapter);
        while (row.find()) {
            classes.computeIfAbsent(row.group(1), key -> new TreeSet<>())
                    .addAll(CODE.matcher(row.group(2)).results().map(name -> name.group(1)).toList());
        }
        return rows(classes);
    }

    private static String chapter(String page, String id) {
        int start = page.indexOf("id=\"" + id + "\"");
        assertThat(start).as("chapter " + id).isNotNegative();
        return page.substring(start, page.indexOf("</chapter>", start));
    }

    private static List<Path> sources(Path root) throws IOException {
        TreeSet<Path> sources = new TreeSet<>();
        for (String folder : SAMPLES) {
            if (Files.isDirectory(root.resolve(folder))) {
                try (Stream<Path> files = Files.walk(root.resolve(folder))) {
                    files.filter(file -> file.toString().endsWith(".java")).forEach(sources::add);
                }
            }
        }
        return List.copyOf(sources);
    }

    private static Path root() {
        Path folder = Path.of("").toAbsolutePath();
        while (folder != null && !Files.exists(folder.resolve(PAGE))) {
            folder = folder.getParent();
        }
        assertThat(folder).as("folder that contains " + PAGE).isNotNull();
        return folder;
    }
}
