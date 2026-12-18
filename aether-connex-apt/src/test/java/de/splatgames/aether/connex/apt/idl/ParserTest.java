package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNoException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ParserTest {

    private static final int MAX_LINES = 1_000;

    private static final int MAX_LINE_CHARACTERS = 512;

    private static final String MARKER = "connex schema 1";

    // What one fill of the decoder's own byte buffer costs, which is the only read past the
    // character the parser stopped on: InputStreamReader hands its work to a decoder that fills
    // 8192 bytes at a time whatever the reader asked for.
    private static final long DECODER_BUFFER_BYTES = 8192L;

    private static final String SIX_MISTAKES = String.join("\n",
            MARKER,
            "package de.splatgames.aether.connex.examples.six",
            "packet Greeting login TO_ACCEPTOR",
            "  text message 0",
            "  text 9lives 16",
            "  bytes payload many",
            "  scalar day ENUM_ORDINAL",
            "  scalar flag BOOLEANISH",
            "  frobnicate x",
            "");

    private static final String REFERENCE_SCHEMA = String.join("\n",
            MARKER,
            "# Every component shape this language reaches, in one packet.",
            "package de.splatgames.aether.connex.examples.hello.packet",
            "",
            "packet AcceptorBoundHelloPacket login TO_ACCEPTOR",
            "  text name 64",
            "  scalar protocolVersion VAR_INT",
            "  bytes challenge 1024",
            "  scalar day ENUM_ORDINAL java.time.DayOfWeek",
            "  repeated scalar entityIds 64 VAR_INT",
            "  repeated text tags 8 16",
            "  repeated bytes signatures 4 1024",
            "",
            "packet InitiatorBoundGreetingPacket login TO_INITIATOR",
            "  text greeting 128",
            "");

    @Test
    void parseRefusesAMaximumOutsideTheRangeItAcceptsBeforeItReadsAnything() {
        assertThatThrownBy(() -> Parser.parse(bytes(""), 0, MAX_LINE_CHARACTERS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxLines");
        assertThatThrownBy(() -> Parser.parse(bytes(""), Parser.LARGEST_MAX_LINES + 1, MAX_LINE_CHARACTERS))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxLines");
        assertThatThrownBy(() -> Parser.parse(bytes(""), MAX_LINES, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxLineCharacters");
        assertThatThrownBy(() -> Parser.parse(bytes(""), MAX_LINES, Parser.LARGEST_MAX_LINE_CHARACTERS + 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("maxLineCharacters");
    }

    @Test
    void thereIsNoWayToParseWithoutStatingBothMaximums() {
        final List<String> signatures = new ArrayList<>();
        for (final Method method : Parser.class.getDeclaredMethods()) {
            if (method.getName().equals("parse") && Modifier.isPublic(method.getModifiers())) {
                signatures.add(Arrays.toString(method.getParameterTypes()));
            }
        }

        assertThat(signatures)
                .as("an overload that defaults either maximum is the one a caller reaches for and "
                        + "the one that forgets, so it must not exist")
                .containsExactly("[class java.io.InputStream, int, int]");
    }

    @Test
    void aFileWithSixMistakesReportsSixDiagnosticsEachWithItsOwnLineAndColumn() {
        final Parser.Result result = parse(SIX_MISTAKES);

        assertThat(result.schema()).isNull();
        assertThat(located(result)).containsExactly(
                "AC5015@4:16",
                "AC5011@5:8",
                "AC5014@6:17",
                "AC5018@7:14",
                "AC5016@8:15",
                "AC5009@9:3");
    }

    @Test
    void eachOfTheSixDiagnosticsNamesADifferentMistakeAndSaysWhatToDoAboutIt() {
        final Parser.Result result = parse(SIX_MISTAKES);

        assertThat(result.problems()).extracting(problem -> problem.code().id())
                .doesNotHaveDuplicates();
        assertThat(result.problems()).allSatisfy(problem -> {
            assertThat(problem.description()).isNotBlank().endsWith(".");
            assertThat(problem.action()).isNotBlank().endsWith(".");
        });
    }

    @Test
    void everyCodeTheParserReportsIsAConstantDeclaredOnTheSharedCatalog() throws IOException {
        final Set<String> reported = new TreeSet<>();
        for (final Arguments arguments : mistakes().toList()) {
            final Object[] values = arguments.get();
            reported.addAll(codesOf(Parser.parse(bytes((String) values[1]), (Integer) values[2],
                    (Integer) values[3])));
        }
        reported.addAll(codesOf(parse(SIX_MISTAKES)));
        reported.addAll(codesOf(moreMistakesThanOneParseReports()));

        assertThat(reported)
                .as("read off what the parser answered rather than off what this file wrote down: "
                        + "a parser that minted its own number would be searchable in one place and "
                        + "explained in none")
                .isSubsetOf(declaredCodeIds())
                .hasSize(18)
                .first().isEqualTo("AC5007");
        assertThat(reported).last().isEqualTo("AC5024");
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("mistakes")
    void aMistakeIsReportedUnderTheCodeThatNamesItAtThePositionThatCausedIt(
            final String mistake, final String text, final int maxLines, final int maxLineCharacters,
            final String code, final int line, final int column) throws IOException {
        final Parser.Result result =
                Parser.parse(bytes(text), maxLines, maxLineCharacters);

        assertThat(result.schema()).isNull();
        assertThat(located(result)).containsExactly(code + "@" + line + ":" + column);
    }

    static Stream<Arguments> mistakes() {
        return Stream.of(
                Arguments.of("a first line that is not a marker at all",
                        "packet Hello login TO_ACCEPTOR\n", MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5007", 1, 1),
                Arguments.of("an empty file",
                        "", MAX_LINES, MAX_LINE_CHARACTERS, "AC5007", 1, 1),
                Arguments.of("a marker naming a version with no reader",
                        "connex schema 9\n", MAX_LINES, MAX_LINE_CHARACTERS, "AC5008", 1, 1),
                Arguments.of("a line beginning with no keyword this language has",
                        packet("  frobnicate x"), MAX_LINES, MAX_LINE_CHARACTERS, "AC5009", 4, 3),
                Arguments.of("a word after repeated that names no shape",
                        packet("  repeated frobnicate x 1 2"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5009", 4, 12),
                Arguments.of("a packet declaration missing a word",
                        MARKER + "\npackage de.a\npacket A login\n", MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5010", 3, 1),
                Arguments.of("a repeated declaration with nothing after the keyword",
                        packet("  repeated"), MAX_LINES, MAX_LINE_CHARACTERS, "AC5010", 4, 3),
                Arguments.of("a packet name that is not a Java identifier",
                        MARKER + "\npackage de.a\npacket 9A login TO_ACCEPTOR\n", MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5011", 3, 8),
                Arguments.of("a package segment that is not a Java identifier",
                        MARKER + "\npackage de.9a\n", MAX_LINES, MAX_LINE_CHARACTERS, "AC5011", 2, 12),
                Arguments.of("an enum type whose first segment is not a Java identifier",
                        packet("  scalar day ENUM_ORDINAL 9java.time.DayOfWeek"), MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5011", 4, 27),
                Arguments.of("a packet named a word Java reserves at a type declaration",
                        MARKER + "\npackage de.a\npacket record login TO_ACCEPTOR\n", MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5012", 3, 8),
                Arguments.of("a component named the generated decode's own buffer parameter",
                        packet("  text $buffer 16"), MAX_LINES, MAX_LINE_CHARACTERS, "AC5013", 4, 8),
                Arguments.of("a component named the count local a repeated sibling above it derives",
                        packet("  repeated text tags 8 16", "  text tags$count 4"), MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5013", 5, 8),
                Arguments.of("a repeated component deriving a local a component above it already uses",
                        packet("  text tags$index 4", "  repeated text tags 8 16"), MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5013", 5, 17),
                Arguments.of("a maximum that is not written as a decimal integer",
                        packet("  text message many"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5014", 4, 16),
                Arguments.of("a maximum that is not greater than zero",
                        packet("  text message 0"), MAX_LINES, MAX_LINE_CHARACTERS, "AC5015", 4, 16),
                Arguments.of("a maximum below zero",
                        packet("  text message -1"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5015", 4, 16),
                Arguments.of("a maximum above the largest a three-byte count can carry",
                        packet("  text message " + (Grammar.LARGEST_BOUND + 1)), MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5015", 4, 16),
                Arguments.of("a maximum too large to be an int at all",
                        packet("  text message 99999999999"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5015", 4, 16),
                Arguments.of("a word that names no wire encoding",
                        packet("  scalar flag BOOLEANISH"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5016", 4, 15),
                Arguments.of("a word that names no packet direction",
                        MARKER + "\npackage de.a\npacket A login SIDEWAYS\n", MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5016", 3, 16),
                Arguments.of("a phase name PhaseId refuses",
                        MARKER + "\npackage de.a\npacket A " + ((char) 1) + " TO_ACCEPTOR\n",
                        MAX_LINES, MAX_LINE_CHARACTERS, "AC5017", 3, 10),
                Arguments.of("an ENUM_ORDINAL scalar naming no enum type",
                        packet("  scalar day ENUM_ORDINAL"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5018", 4, 14),
                Arguments.of("an enum type stated beside an encoding that reads none",
                        packet("  scalar id VAR_INT java.time.DayOfWeek"), MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5018", 4, 21),
                Arguments.of("a component declared before any packet",
                        MARKER + "\n  text message 16\n", MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5019", 2, 3),
                Arguments.of("a packet declared before any package",
                        MARKER + "\npacket A login TO_ACCEPTOR\n", MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5019", 2, 1),
                Arguments.of("two components of one packet named alike",
                        packet("  text m 16", "  text m 32"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5020", 5, 8),
                Arguments.of("two packets of one package named alike",
                        MARKER + "\npackage de.a\npacket A login TO_ACCEPTOR\n"
                                + "packet A login TO_INITIATOR\n",
                        MAX_LINES, MAX_LINE_CHARACTERS, "AC5020", 4, 8),
                Arguments.of("a file with more lines than the parse allows",
                        MARKER + "\npackage de.a\npacket A login TO_ACCEPTOR\n", 2,
                        MAX_LINE_CHARACTERS, "AC5021", 3, 1),
                Arguments.of("a line with more characters than the parse allows",
                        MARKER + "\n", MAX_LINES, 8, "AC5022", 1, 9),
                Arguments.of("a first line that is a marker with one character too many",
                        "connex schema 1 \npackage de.a\n", MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5007", 1, 1),
                Arguments.of("a second version marker below the first line",
                        MARKER + "\npackage de.a\n" + MARKER + "\n", MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5024", 3, 1),
                Arguments.of("a second version marker naming a version with no reader",
                        MARKER + "\npackage de.a\nconnex schema 9\n", MAX_LINES,
                        MAX_LINE_CHARACTERS, "AC5024", 3, 1),
                Arguments.of("a maximum spelled with a leading plus",
                        packet("  text message +16"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5014", 4, 16),
                Arguments.of("a maximum spelled with a leading zero",
                        packet("  text message 0016"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5014", 4, 16),
                Arguments.of("a maximum spelled in another numeral system's digits",
                        packet("  text message \u0661\u0666"), MAX_LINES, MAX_LINE_CHARACTERS,
                        "AC5014", 4, 16),
                Arguments.of("a package line refused, and a packet below it that would repeat a name",
                        MARKER + "\npackage de.a\npacket A login TO_ACCEPTOR\npackage de.9b\n"
                                + "packet A login TO_ACCEPTOR\n",
                        MAX_LINES, MAX_LINE_CHARACTERS, "AC5011", 4, 12));
    }

    @Test
    void aWellFormedSchemaBecomesTheModelItDeclares() {
        final Parser.Result result = parse(REFERENCE_SCHEMA);

        assertThat(result.problems()).isEmpty();
        assertThat(result.schema()).isEqualTo(new Grammar.Schema(Grammar.Version.V1, List.of(
                new Grammar.Packet("de.splatgames.aether.connex.examples.hello.packet",
                        "AcceptorBoundHelloPacket", PhaseId.of("login"),
                        PacketDirection.TO_ACCEPTOR, List.of(
                        new Grammar.Component.Text("name", 64),
                        new Grammar.Component.Scalar("protocolVersion", Wire.Encoding.VAR_INT, null),
                        new Grammar.Component.ByteArray("challenge", 1024),
                        new Grammar.Component.Scalar("day", Wire.Encoding.ENUM_ORDINAL,
                                "java.time.DayOfWeek"),
                        new Grammar.Component.RepeatedScalar("entityIds", 64,
                                Wire.Encoding.VAR_INT, null),
                        new Grammar.Component.RepeatedText("tags", 8, 16),
                        new Grammar.Component.RepeatedByteArray("signatures", 4, 1024))),
                new Grammar.Packet("de.splatgames.aether.connex.examples.hello.packet",
                        "InitiatorBoundGreetingPacket", PhaseId.of("login"),
                        PacketDirection.TO_INITIATOR,
                        List.of(new Grammar.Component.Text("greeting", 128))))));
    }

    @Test
    void aSchemaWrittenWithCarriageReturnsReadsAsOneWrittenWithout() {
        final Parser.Result withCrLf = parse(REFERENCE_SCHEMA.replace("\n", "\r\n"));

        assertThat(withCrLf.problems()).isEmpty();
        assertThat(withCrLf.schema()).isEqualTo(parse(REFERENCE_SCHEMA).schema());
    }

    @Test
    void aLineTerminatorCostsNothingOfTheLengthTheLineIsMeasuredBy() throws IOException {
        final String body = MARKER + "\npackage de.a\n";

        final Parser.Result withLf = Parser.parse(bytes(body), MAX_LINES, MARKER.length());
        final Parser.Result withCrLf =
                Parser.parse(bytes(body.replace("\n", "\r\n")), MAX_LINES, MARKER.length());

        assertThat(withLf.problems()).isEmpty();
        assertThat(withCrLf.problems())
                .as("the carriage return of a CR LF terminator is not a character of the line, so a "
                        + "line of exactly the maximum reads the same under either ending - which "
                        + "is what the format promises a checkout that rewrote them")
                .isEmpty();
        assertThat(withCrLf.schema()).isEqualTo(withLf.schema());
    }

    @Test
    void aCarriageReturnInsideALineIsACharacterOfItAndIsMeasuredAsOne() throws IOException {
        final Parser.Result result =
                Parser.parse(bytes(MARKER + "\npackage\rde.abcde\n"), MAX_LINES,
                        MARKER.length());

        assertThat(located(result))
                .as("only the terminator is exempt: a carriage return anywhere else is text, and a "
                        + "line of sixteen characters is refused at the sixteenth")
                .containsExactly("AC5022@2:16");
    }

    @Test
    void aCommentLineAndABlankLineDeclareNothing() {
        final Parser.Result result = parse(String.join("\n",
                MARKER,
                "",
                "   ",
                "# packet Ignored login TO_ACCEPTOR",
                "   # indented, and still a comment",
                ""));

        assertThat(result.problems()).isEmpty();
        assertThat(result.schema()).isEqualTo(new Grammar.Schema(Grammar.Version.V1, List.of()));
    }

    @Test
    void aResultCarriesASchemaOrProblemsAndNeverBothAndNeverNeither() {
        assertThatThrownBy(() -> new Parser.Result(null, List.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("never with neither");
        assertThatThrownBy(() -> new Parser.Result(
                new Grammar.Schema(Grammar.Version.V1, List.of()),
                List.of(new Parser.Problem(Diagnostics.SCHEMA_LINE_IS_TOO_LONG,
                        new Parser.Position(1, 1), "a.", "b."))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("never with both");
    }

    @Test
    void aPositionIsOneBasedInBothLineAndColumn() {
        assertThatThrownBy(() -> new Parser.Position(0, 1))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("names no line");
        assertThatThrownBy(() -> new Parser.Position(1, 0))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("names no character");
    }

    @Test
    @Timeout(30)
    void aLineLongerThanTheMaximumIsRefusedWithoutReadingTheRestOfTheLine() throws IOException {
        final CountingEndlessBytes endless = new CountingEndlessBytes("a");

        final Parser.Result result = Parser.parse(endless, 100, 64);

        assertThat(located(result)).containsExactly("AC5022@1:65");
        assertThat(endless.delivered())
                .as("the character that would take a line past the maximum is never appended and "
                        + "the rest of the line is never read, so an endless line costs the "
                        + "maximum and the one buffer the decoder fills to reach it")
                .isLessThanOrEqualTo(64 + DECODER_BUFFER_BYTES);
    }

    @Test
    @Timeout(30)
    void aFileWithMoreLinesThanTheMaximumIsRefusedWithoutReadingTheRestOfTheFile()
            throws IOException {
        final CountingEndlessBytes endless = new CountingEndlessBytes("\n");
        final InputStream source = new SequenceInputStream(bytes(MARKER + "\n"), endless);

        final Parser.Result result = Parser.parse(source, 10, 64);

        assertThat(located(result)).containsExactly("AC5021@11:1");
        assertThat(endless.delivered())
                .as("one byte per line past the marker, up to the line the maximum names, and the "
                        + "one buffer the decoder fills to reach it")
                .isLessThanOrEqualTo(10 + DECODER_BUFFER_BYTES);
    }

    // The axis neither maximum bounds: a problem is retained per mistake rather than per line, each
    // quoting text out of the file, so the two maxima bound the file and their product bounds what
    // one parse holds. This reads a file that is nothing but mistakes, at the largest line count the
    // parser accepts, and asserts both bounds that close it - how many problems are kept, and how
    // much of a word one of them quotes.
    @Test
    @Timeout(60)
    void aFileOfNothingButLongMistakesIsBoundedInWhatItKeepsAndInWhatItQuotes() throws IOException {
        final String word = "frobnicate" + "z".repeat(MAX_LINE_CHARACTERS - "frobnicate".length());
        final CountingEndlessBytes endless = new CountingEndlessBytes(word + "\n");
        final InputStream source = new SequenceInputStream(bytes(MARKER + "\n"), endless);

        final Parser.Result result =
                Parser.parse(source, Parser.LARGEST_MAX_LINES, MAX_LINE_CHARACTERS);

        assertThat(result.problems()).hasSize(Parser.MAX_PROBLEMS_COLLECTED);
        assertThat(result.problems().getLast().code())
                .as("the parse stops with a code of its own rather than answering a list that "
                        + "looks whole")
                .isEqualTo(Diagnostics.SCHEMA_HAS_TOO_MANY_PROBLEMS);
        assertThat(result.problems().getFirst().description())
                .as("a description quotes the word cut rather than whole, or one problem retains a "
                        + "line of the file and a parse retains as many of those as it collects")
                .doesNotContain(word)
                .contains("frobnicate")
                .contains("...");
        assertThat(retainedCharacters(result))
                .as("what a parse holds is a constant of this parser rather than a product of the "
                        + "two maxima it was given")
                .isLessThan(Parser.MAX_PROBLEMS_COLLECTED * 512L);
        assertThat(endless.delivered())
                .as("nothing past the problem the parse stopped on is read")
                .isLessThanOrEqualTo(
                        (long) Parser.MAX_PROBLEMS_COLLECTED * (MAX_LINE_CHARACTERS + 1)
                                + DECODER_BUFFER_BYTES);
    }

    @Test
    void aWordJoinedByAnInvisibleCharacterSaysWhichCharacterAndWhere() {
        final Parser.Result result = parse(packet("  text\u00A0m 16"));

        assertThat(located(result)).containsExactly("AC5009@4:3");
        assertThat(result.problems().getFirst().description())
                .as("a no-break space joins the two words, so the diagnostic renders a word that "
                        + "reads like two and has to say which character did it and where")
                .contains("U+00A0")
                .contains("NO-BREAK SPACE")
                .contains("at column 7");
    }

    @Test
    @Timeout(60)
    void everyTruncationOfAWellFormedSchemaIsAnsweredRatherThanThrown() {
        final byte[] whole = REFERENCE_SCHEMA.getBytes(StandardCharsets.UTF_8);

        for (int length = 0; length <= whole.length; length++) {
            final byte[] prefix = Arrays.copyOf(whole, length);
            assertThatNoException()
                    .as("a schema cut off after " + length + " bytes")
                    .isThrownBy(() -> Parser.parse(new ByteArrayInputStream(prefix), MAX_LINES,
                            MAX_LINE_CHARACTERS));
        }
    }

    @Test
    @Timeout(60)
    void noSequenceOfBytesMakesTheParserThrowRatherThanAnswer() {
        final Random random = new Random(20260908L);
        final List<String> escaped = new ArrayList<>();

        for (int trial = 0; trial < 5_000; trial++) {
            final byte[] body = new byte[random.nextInt(240)];
            random.nextBytes(body);
            final byte[] input = concatenated(bytesOf(MARKER + "\n"), body);
            try {
                Parser.parse(new ByteArrayInputStream(input), MAX_LINES, MAX_LINE_CHARACTERS);
            } catch (final RuntimeException | IOException escapee) {
                escaped.add(Arrays.toString(input) + " -> " + escapee);
            }
        }

        assertThat(escaped)
                .as("every rule the model refuses in a constructor is evaluated before the "
                        + "constructor is called, so no crafted file reaches an exception the model "
                        + "raises for a programming mistake")
                .isEmpty();
    }

    @Test
    void bytesThatAreNotValidUtf8AreReportedAtAPositionRatherThanThrown() throws IOException {
        final byte[] input = concatenated(
                concatenated(bytesOf(MARKER + "\npackage de.a\npacket "),
                        new byte[]{(byte) 0xFF, (byte) 0xFE}),
                bytesOf(" login TO_ACCEPTOR\n"));

        final Parser.Result result =
                Parser.parse(new ByteArrayInputStream(input), MAX_LINES, MAX_LINE_CHARACTERS);

        assertThat(located(result)).containsExactly("AC5011@3:8");
    }

    @Test
    void aFileWithNoReadableMarkerIsRefusedWithoutReadingAnyDeclaration() {
        final Parser.Result result = parse(String.join("\n",
                "connex schema 9",
                "package de.a",
                "  text message 0",
                ""));

        assertThat(located(result))
                .as("nothing after an unreadable first line is worth reading, so the mistakes "
                        + "below it are not reported alongside a file that is not a schema")
                .containsExactly("AC5008@1:1");
    }

    private static Parser.Result parse(final String text) {
        try {
            return Parser.parse(bytes(text), MAX_LINES, MAX_LINE_CHARACTERS);
        } catch (final IOException impossible) {
            throw new UncheckedIOException("A byte array in memory cannot fail to read", impossible);
        }
    }

    private static String packet(final String... components) {
        final StringBuilder text = new StringBuilder(MARKER)
                .append("\npackage de.a\npacket A login TO_ACCEPTOR\n");
        for (final String component : components) {
            text.append(component).append('\n');
        }
        return text.toString();
    }

    private static Parser.Result moreMistakesThanOneParseReports() {
        final StringBuilder text = new StringBuilder(MARKER).append('\n');
        for (int line = 0; line < Parser.MAX_PROBLEMS_COLLECTED + 10; line++) {
            text.append("frobnicate\n");
        }
        return parse(text.toString());
    }

    private static List<String> codesOf(final Parser.Result result) {
        return result.problems().stream().map(problem -> problem.code().id()).toList();
    }

    private static long retainedCharacters(final Parser.Result result) {
        long characters = 0;
        for (final Parser.Problem problem : result.problems()) {
            characters += problem.description().length() + problem.action().length();
        }
        return characters;
    }

    private static List<String> located(final Parser.Result result) {
        return result.problems().stream()
                .map(problem -> problem.code().id() + "@" + problem.position().line() + ":"
                        + problem.position().column())
                .toList();
    }

    private static Set<String> declaredCodeIds() {
        final Set<String> ids = new TreeSet<>();
        for (final Field field : Diagnostics.class.getDeclaredFields()) {
            if (!field.getType().equals(DiagnosticCode.class)) {
                continue;
            }
            try {
                ids.add(((DiagnosticCode) field.get(null)).id());
            } catch (final IllegalAccessException unreadable) {
                throw new IllegalStateException("Failed to read " + field.getName()
                        + " off the catalog", unreadable);
            }
        }
        return ids;
    }

    private static ByteArrayInputStream bytes(final String text) {
        return new ByteArrayInputStream(bytesOf(text));
    }

    private static byte[] bytesOf(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] concatenated(final byte[] first, final byte[] second) {
        final byte[] joined = Arrays.copyOf(first, first.length + second.length);
        System.arraycopy(second, 0, joined, first.length, second.length);
        return joined;
    }

    // A stream that never ends, so the assertion on how much of it was consumed is a statement
    // about the parser's bound rather than about the fixture's size.
    private static final class CountingEndlessBytes extends InputStream {

        private final byte[] pattern;

        private int index;

        private long delivered;

        private CountingEndlessBytes(final String pattern) {
            this.pattern = pattern.getBytes(StandardCharsets.UTF_8);
        }

        @Override
        public int read() {
            this.delivered++;
            final byte value = this.pattern[this.index];
            this.index = (this.index + 1) % this.pattern.length;
            return value & 0xFF;
        }

        private long delivered() {
            return this.delivered;
        }
    }
}
