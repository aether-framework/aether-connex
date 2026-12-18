package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.apt.RepositoryRoot;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.Arguments;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class RefusalSentenceTest {

    private static final String HEADER = """
            # Every sentence this module refuses with, pinned whole.
            #
            # Assertions elsewhere check that a refusal contains the facts a developer needs. That is
            # not enough on its own: a substring assertion survives anything prepended or appended, so
            # a sentence can be corrupted at either end and every one of them stays green. This file
            # is the whole sentence, and a change to any of them is a diff here.
            #
            # A character outside printable ASCII is written as an escape, so that a file quoting a
            # control character back is still a file somebody can review.
            """;

    private static final String MODEL_GOLDEN = "refusal/model.txt";

    private static final String SCHEMA_GOLDEN = "refusal/schema.txt";

    /**
     * The one sentence in the model that nothing can reach: the loop above it answers for every
     * code point the predicate answers for, so a name that is not an identifier always fails
     * earlier and more usefully. It is kept as a defensive raiser and is therefore not in the
     * golden.
     */
    private static final String UNREACHABLE_MODEL_REFUSAL = " is not a usable Java identifier: \"";

    private static final String PARSER_SOURCE =
            "aether-connex-apt/src/main/java/de/splatgames/aether/connex/apt/idl/Parser.java";

    private static final String MODEL_SOURCE =
            "aether-connex-apt/src/main/java/de/splatgames/aether/connex/apt/idl/GrammarChecks.java";

    private static final String BUFFER_LOCAL = "$buffer";

    private static final String PACKAGE = "com.example";

    @Test
    void everyRefusalTheModelMakesReadsAsTheGoldenTextSaysItDoes() throws IOException {
        assertThat(modelRefusals()).isEqualTo(golden(MODEL_GOLDEN));
    }

    @Test
    void everyMistakeThisLanguageHasReportsTheGoldenSentences() throws IOException {
        assertThat(schemaRefusals()).isEqualTo(golden(SCHEMA_GOLDEN));
    }

    @Test
    void everySentenceTheModelCanRefuseWithIsInTheGolden() throws IOException {
        final String source = Files.readString(RepositoryRoot.path().resolve(MODEL_SOURCE),
                StandardCharsets.UTF_8);
        final List<String> sentences = raisedSentences(source);
        final String golden = modelRefusals();
        final List<String> uncovered = new ArrayList<>();
        for (final String sentence : sentences) {
            if (!golden.contains(sentence)) {
                uncovered.add(sentence);
            }
        }

        assertThat(sentences)
                .as("the scan must find the refusals, or this guard passes by looking at nothing")
                .hasSizeGreaterThan(10);
        assertThat(uncovered)
                .as("every place " + MODEL_SOURCE + " refuses something has a case here, so a "
                        + "refusal added there without one fails rather than going unpinned. The "
                        + "one exception is listed below and is the sentence nothing can reach")
                .containsExactly(UNREACHABLE_MODEL_REFUSAL);
    }

    @Test
    void everyCodeTheParserReportsHasItsSentencesInTheGolden() throws IOException {
        final String source = Files.readString(RepositoryRoot.path().resolve(PARSER_SOURCE),
                StandardCharsets.UTF_8);
        final List<String> reported = codesNamedIn(source);
        final String golden = schemaRefusals();
        final List<String> missing = reported.stream().filter(id -> !golden.contains(id)).toList();

        assertThat(reported)
                .as("the scan must find the codes, or this guard passes by looking at nothing")
                .hasSizeGreaterThan(10);
        assertThat(missing)
                .as("a code the parser can report but the golden never produces is a pair of "
                        + "sentences nothing holds; the shared corpus carries most of them and "
                        + "schemaCases() adds the one it cannot")
                .isEmpty();
    }

    @Test
    void noRefusalNamesATypeThisModuleDeclares() throws IOException {
        final List<String> named = new ArrayList<>();
        final String refusals = modelRefusals() + schemaRefusals();
        for (final String type : typesThisModuleDeclares()) {
            if (refusals.contains(type + ".")) {
                named.add(type);
            }
        }

        assertThat(named)
                .as("a refusal is read by somebody holding a schema file or a packet declaration, "
                        + "and a class of this module is not something they can act on. This is "
                        + "also the shape the substring assertions could not see: a type name "
                        + "prepended to a sentence leaves every contains() green")
                .isEmpty();
    }

    @Test
    void aChangedSentenceFailsTheComparison() throws IOException {
        final String golden = golden(MODEL_GOLDEN);
        final String corrupted = golden.replace("Component message states",
                "Grammar.Component message states");

        assertThat(corrupted)
                .as("the corruption this proves against is the one that actually happened, and it "
                        + "is a prefix, so it has to be a comparison of whole sentences that "
                        + "catches it")
                .isNotEqualTo(golden);
        assertThat(modelRefusals())
                .as("the comparison sees a sentence that gained a prefix, which is what every "
                        + "contains() in this module misses")
                .isNotEqualTo(corrupted);
    }

    private static List<Case> modelCases() {
        final List<Case> cases = new ArrayList<>();
        cases.add(new Case("a maximum that is not greater than zero",
                () -> new Grammar.Component.Text("message", 0)));
        cases.add(new Case("a name that is empty",
                () -> new Grammar.Component.Text("", 16)));
        cases.add(new Case("a name that is a Java keyword",
                () -> new Grammar.Component.Text("class", 16)));
        cases.add(new Case("a name carrying a character no identifier may hold",
                () -> new Grammar.Component.Text("na me", 16)));
        cases.add(new Case("a component named the local the generated decode keeps for itself",
                () -> new Grammar.Component.Text(BUFFER_LOCAL, 16)));
        cases.add(new Case("a packet named a word Java reserves at a type declaration",
                () -> new Grammar.Packet(PACKAGE, "record", PhaseId.of("login"),
                        PacketDirection.TO_ACCEPTOR, List.of())));
        cases.add(new Case("a dotted name that is empty",
                () -> new Grammar.Packet("", "Hello", PhaseId.of("login"),
                        PacketDirection.TO_ACCEPTOR, List.of())));
        cases.add(new Case("an enum ordinal naming no enum type",
                () -> new Grammar.Component.Scalar("day", Wire.Encoding.ENUM_ORDINAL, null)));
        cases.add(new Case("an enum type stated beside an encoding that reads none",
                () -> new Grammar.Component.Scalar("count", Wire.Encoding.VAR_INT,
                        PACKAGE + ".Day")));
        cases.add(new Case("an enum type whose first segment is not a Java identifier",
                () -> new Grammar.Component.Scalar("day", Wire.Encoding.ENUM_ORDINAL, "1Day")));
        cases.add(new Case("two components of one packet named alike",
                () -> new Grammar.Packet(PACKAGE, "Hello", PhaseId.of("login"),
                        PacketDirection.TO_ACCEPTOR,
                        List.of(new Grammar.Component.Text("name", 16),
                                new Grammar.Component.Text("name", 32)))));
        cases.add(new Case("a component named a local a repeated sibling derives",
                () -> new Grammar.Packet(PACKAGE, "Hello", PhaseId.of("login"),
                        PacketDirection.TO_ACCEPTOR,
                        List.of(new Grammar.Component.RepeatedText("tag", 4, 16),
                                new Grammar.Component.Text("tag$count", 16)))));
        cases.add(new Case("two packets of one package named alike",
                () -> new Grammar.Schema(Grammar.Version.V1, List.of(
                        new Grammar.Packet(PACKAGE, "Hello", PhaseId.of("login"),
                                PacketDirection.TO_ACCEPTOR, List.of()),
                        new Grammar.Packet(PACKAGE, "Hello", PhaseId.of("login"),
                                PacketDirection.TO_INITIATOR, List.of())))));
        return cases;
    }

    private static String modelRefusals() {
        final StringBuilder out = new StringBuilder(HEADER);
        for (final Case one : modelCases()) {
            out.append('\n').append(one.label()).append('\n').append(printable(refusalOf(one)))
                    .append('\n');
        }
        return out.toString();
    }

    private static String schemaRefusals() {
        final StringBuilder out = new StringBuilder(HEADER);
        for (final Arguments arguments : schemaCases()) {
            final Object[] values = arguments.get();
            final Parser.Result result = parse((String) values[1], (Integer) values[2],
                    (Integer) values[3]);
            final Parser.Problem problem = "AC5023".equals(values[4])
                    ? result.problems().getLast()
                    : result.problems().getFirst();
            out.append('\n').append(values[0]).append('\n')
                    .append(problem.code().id()).append('@').append(problem.position().line())
                    .append(':').append(problem.position().column()).append('\n')
                    .append(printable(problem.description())).append('\n')
                    .append(printable(problem.action())).append('\n');
        }
        return out.toString();
    }

    // ParserTest's own corpus, so the two cannot drift into covering different mistakes, plus the
    // one refusal that corpus cannot carry: the parse stopping because it has collected as many
    // problems as it reports needs a file with that many mistakes in it, which is built rather than
    // written out.
    private static List<Arguments> schemaCases() {
        final List<Arguments> cases = new ArrayList<>(ParserTest.mistakes().toList());
        final StringBuilder tooMany = new StringBuilder("connex schema 1\n");
        for (int line = 0; line < Parser.MAX_PROBLEMS_COLLECTED; line++) {
            tooMany.append("frobnicate\n");
        }
        cases.add(Arguments.of("a file carrying more mistakes than one parse reports",
                tooMany.toString(), 100_000, 512, "AC5023", 0, 0));
        return cases;
    }

    private static Parser.Result parse(final String text, final int maxLines,
                                       final int maxLineCharacters) {
        try (InputStream source =
                     new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8))) {
            return Parser.parse(source, maxLines, maxLineCharacters);
        } catch (final IOException impossible) {
            throw new AssertionError("Reading a byte array cannot fail.", impossible);
        }
    }

    private static String refusalOf(final Case one) {
        try {
            one.body().run();
        } catch (final IllegalArgumentException refused) {
            return String.valueOf(refused.getMessage());
        }
        return "NOTHING WAS REFUSED";
    }

    private static String printable(final String text) {
        final StringBuilder out = new StringBuilder(text.length());
        for (int index = 0; index < text.length(); index++) {
            final char value = text.charAt(index);
            if (value >= ' ' && value <= '~') {
                out.append(value);
            } else {
                out.append(String.format("\\u%04X", (int) value));
            }
        }
        return out.toString();
    }

    // The longest literal of each raiser, which is the part of its sentence that is distinctive:
    // a template beginning with a variable has a short leading fragment that several refusals
    // share, and the tail is what tells them apart.
    private static List<String> raisedSentences(final String source) {
        final List<String> sentences = new ArrayList<>();
        final Matcher raiser = Pattern.compile("throw new IllegalArgumentException\\((.*?)\\);",
                Pattern.DOTALL).matcher(source);
        while (raiser.find()) {
            String longest = "";
            final Matcher literal =
                    Pattern.compile("\"(?:[^\"\\\\]|\\\\.)*\"").matcher(raiser.group(1));
            while (literal.find()) {
                final String text = unescape(literal.group());
                if (text.length() > longest.length()) {
                    longest = text;
                }
            }
            if (!longest.isBlank()) {
                sentences.add(longest);
            }
        }
        return sentences;
    }

    private static List<String> codesNamedIn(final String source) throws IOException {
        final List<String> ids = new ArrayList<>();
        final Matcher named = Pattern.compile("Diagnostics\\.([A-Z][A-Z0-9_]+)").matcher(source);
        while (named.find()) {
            final String id = idOf(named.group(1));
            if (!ids.contains(id)) {
                ids.add(id);
            }
        }
        return ids;
    }

    private static String idOf(final String constant) throws IOException {
        try {
            return ((DiagnosticCode) Diagnostics.class.getField(constant).get(null)).id();
        } catch (final ReflectiveOperationException absent) {
            throw new IOException("Diagnostics declares no constant named " + constant, absent);
        }
    }

    private static String unescape(final String literal) {
        return literal.substring(1, literal.length() - 1)
                .replace("\\\"", "\"")
                .replace("\\n", "\n")
                .replace("\\\\", "\\");
    }

    private static List<String> typesThisModuleDeclares() throws IOException {
        final Path main = RepositoryRoot.path().resolve("aether-connex-apt/src/main/java");
        try (var files = Files.walk(main)) {
            return files.filter(file -> file.getFileName().toString().endsWith(".java"))
                    .map(file -> file.getFileName().toString().replace(".java", ""))
                    .filter(name -> !"package-info".equals(name))
                    .sorted()
                    .toList();
        }
    }

    private static String golden(final String resource) throws IOException {
        try (InputStream text = RefusalSentenceTest.class.getResourceAsStream(resource)) {
            assertThat(text)
                    .as("the golden text is committed at " + resource + " beside this test and "
                            + "reaches it from the test classpath")
                    .isNotNull();
            final String golden = new String(text.readAllBytes(), StandardCharsets.UTF_8);
            assertThat(golden)
                    .as("the golden text carries a carriage return; nothing here writes one, so "
                            + "this checkout translated the committed LF line endings to CRLF and "
                            + "every comparison would fail for that reason alone")
                    .doesNotContain("\r");
            return golden;
        }
    }

    private record Case(String label, Runnable body) {
    }
}
