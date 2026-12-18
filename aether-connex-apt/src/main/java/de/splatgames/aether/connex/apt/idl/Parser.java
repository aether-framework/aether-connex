package de.splatgames.aether.connex.apt.idl;

import de.splatgames.aether.connex.api.annotation.Wire;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.api.diagnostic.Diagnostics;
import de.splatgames.aether.connex.api.protocol.PacketDirection;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Objects;
import java.util.Set;

/**
 * Reads a schema file into the {@link Grammar} model, answering with a schema or with every mistake
 * the file carries.
 *
 * <p>This is the text half of the third way to declare a packet: {@link Grammar} says what a schema
 * means once it has been read, and this class says what a schema looks like. It never throws for
 * anything a schema author wrote - a mistake is a {@link Problem} in the returned {@link Result},
 * carrying the line and the column that produced it, an {@code AC####} code from
 * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics} and a line saying what to do about
 * it. Six mistakes cost one parse rather than six.
 *
 * <h2>The language</h2>
 *
 * <p>A schema is line oriented: one declaration per line, and a line is the unit of recovery, so a
 * mistake costs its own line and nothing after it. Words within a line are separated by spaces or
 * tabs. A line whose first non-blank character is {@code #} is a comment, and a blank line means
 * nothing. The first line is the version marker {@link Grammar.Version#marker()} returns and no
 * other line may be one.
 *
 * <table class="striped">
 *   <caption>Every declaration this language has</caption>
 *   <thead>
 *     <tr><th scope="col">Declaration</th><th scope="col">Builds</th></tr>
 *   </thead>
 *   <tbody>
 *     <tr><td>{@code package <dotted name>}</td><td>nothing on its own; every {@code packet} after
 *         it lands in that package, until another {@code package} line replaces it</td></tr>
 *     <tr><td>{@code packet <name> <phase> <direction>}</td><td>{@link Grammar.Packet}, holding
 *         every component declared under it until the next {@code packet} or {@code package}
 *         line</td></tr>
 *     <tr><td>{@code scalar <name> <encoding> [<enum type>]}</td>
 *         <td>{@link Grammar.Component.Scalar}</td></tr>
 *     <tr><td>{@code text <name> <max bytes>}</td><td>{@link Grammar.Component.Text}</td></tr>
 *     <tr><td>{@code bytes <name> <max length>}</td>
 *         <td>{@link Grammar.Component.ByteArray}</td></tr>
 *     <tr><td>{@code repeated scalar <name> <max elements> <encoding> [<enum type>]}</td>
 *         <td>{@link Grammar.Component.RepeatedScalar}</td></tr>
 *     <tr><td>{@code repeated text <name> <max elements> <max bytes>}</td>
 *         <td>{@link Grammar.Component.RepeatedText}</td></tr>
 *     <tr><td>{@code repeated bytes <name> <max elements> <max length>}</td>
 *         <td>{@link Grammar.Component.RepeatedByteArray}</td></tr>
 *   </tbody>
 * </table>
 *
 * <p>A direction is written as the name of the
 * {@link de.splatgames.aether.connex.api.protocol.PacketDirection} constant it means, and an
 * encoding as the name of the {@link de.splatgames.aether.connex.api.annotation.Wire.Encoding}
 * constant it means. That is one rule rather than two vocabularies, and it is why a constant added
 * to either enumeration is a word this language spells without editing this file. An enum type is
 * the fully qualified name {@code Wire.Encoding.ENUM_ORDINAL} renders into
 * {@code readEnum(<type>.class)}, and it is stated for that encoding and refused for every other,
 * exactly as {@link Grammar.Component.Scalar} requires.
 *
 * <p>There is no nesting: the model has three fixed levels and this language has three kinds of
 * line, so a schema cannot describe a shape past one level of repetition and no production here is
 * recursive.
 *
 * <h2>Limits</h2>
 *
 * <p>A schema read from a dependency is input somebody else wrote, so the number of lines and the
 * length of one line are both bounded, and neither has a form without a bound: {@link
 * #parse(InputStream, int, int)} takes both as required parameters. A caller's own maximum is in
 * turn bounded by {@link #LARGEST_MAX_LINES} and {@link #LARGEST_MAX_LINE_CHARACTERS}, and a maximum
 * outside those ranges is a mistake by the caller rather than by the file, so it is an
 * {@link IllegalArgumentException} rather than a {@link Problem}.
 *
 * <p>A line is refused before it is accumulated rather than after: the character that would take a
 * line past the maximum is never appended, so a file that is one enormous line costs the maximum and
 * not the file. A line's terminator is not part of the line, so a file written with {@code CR LF}
 * measures the same as the same file written with {@code LF}. Past either limit the parse stops with
 * {@code AC5021} or {@code AC5022}, carrying the position where the limit was reached - a refusal
 * with a code and a location, never a truncated schema that looks complete.
 *
 * <p>What a parse retains is bounded as well as what it reads. Every mistake is retained as a
 * {@link Problem} quoting text out of the file, and one line can carry one, so the two maxima above
 * bound the file and their product bounds nothing: {@link #MAX_PROBLEMS_COLLECTED} is the third
 * bound and {@code AC5023} is what a parse stops with when it is reached. A description quotes a
 * word back cut to a length a developer can read rather than to whatever length the file gave it.
 *
 * <h2>Diagnostics</h2>
 *
 * <p>{@code AC5007} and {@code AC5008} refuse the file outright, because a file with no readable
 * marker is not a schema this release can read and nothing after the first line is worth reading.
 * Every other code - {@code AC5009} through {@code AC5024} - is collected, and the parse continues
 * at the next line.
 *
 * <h2>Thread safety</h2>
 *
 * <p>This class holds no state. Every value it returns is immutable, and two threads may parse two
 * streams at once.
 *
 * {@snippet lang=java :
 * String text = """
 *         connex schema 1
 *         package de.splatgames.aether.connex.examples.hello.packet
 *
 *         packet AcceptorBoundHelloPacket login TO_ACCEPTOR
 *           text name 64
 *         """;
 *
 * Parser.Result result = Parser.parse(
 *         new ByteArrayInputStream(text.getBytes(Grammar.ENCODING)), 1_000, 512);
 *
 * Grammar.Schema schema = result.schema();
 * if (schema == null) {
 *     for (Parser.Problem problem : result.problems()) {
 *         System.err.println(problem.position().line() + ":" + problem.position().column() + ": "
 *                 + problem.code().id() + " " + problem.description() + " " + problem.action());
 *     }
 * } else {
 *     schema.packets().getFirst().name(); // "AcceptorBoundHelloPacket"
 * }
 * }
 *
 * @author Erik Pförtner
 * @see Grammar
 * @since 0.1.0
 */
public final class Parser {

    /**
     * The largest number of lines a caller may allow a schema file, and the ceiling the maximum
     * {@link #parse(InputStream, int, int)} takes is itself checked against.
     *
     * <p>A schema declares packets a developer wrote by hand; a million lines is far past any file
     * anybody maintains, and a caller with no reason to choose is better served by a much smaller
     * number than by this one.
     */
    public static final int LARGEST_MAX_LINES = 1_000_000;

    /**
     * The largest number of characters a caller may allow one line, counted in UTF-16 code units,
     * and the ceiling the maximum {@link #parse(InputStream, int, int)} takes is itself checked
     * against.
     *
     * <p>The longest line this language can need holds a package name, a type name, a phase and a
     * direction, so this ceiling is generous by a wide margin and exists to bound a crafted file
     * rather than to fit a real one.
     */
    public static final int LARGEST_MAX_LINE_CHARACTERS = 65_536;

    /**
     * The largest number of problems one parse collects, after which it stops with {@code AC5023}
     * as its last problem.
     *
     * <p>Neither maximum {@link #parse(InputStream, int, int)} takes bounds this on its own: a
     * problem is collected per mistake rather than per line, and a single line can carry one, so a
     * file of a million short mistakes retains a million problems each holding text out of the
     * file. The product of the two maxima is what that costs, and nothing bounded it. A developer
     * reads the first handful of a build's diagnostics anyway, so this ceiling costs a real file
     * nothing and costs a crafted one everything past it.
     */
    public static final int MAX_PROBLEMS_COLLECTED = 200;

    /**
     * The word that opens a package declaration, putting a package in force below it.
     */
    private static final String KEYWORD_PACKAGE = "package";

    /**
     * The word that opens a packet declaration, closing whatever packet was open.
     */
    private static final String KEYWORD_PACKET = "packet";

    /**
     * The word that opens a scalar component, and the second word of a repeated scalar.
     */
    private static final String KEYWORD_SCALAR = "scalar";

    /**
     * The word that opens a text component, and the second word of a repeated text.
     */
    private static final String KEYWORD_TEXT = "text";

    /**
     * The word that opens a byte-array component, and the second word of a repeated one.
     */
    private static final String KEYWORD_BYTES = "bytes";

    /**
     * The word that opens any repetition, followed by the word naming which one.
     */
    private static final String KEYWORD_REPEATED = "repeated";

    /**
     * The character that makes a line a comment, read at the first non-blank position.
     */
    private static final char COMMENT_MARK = '#';

    /**
     * What joins a package to a packet name when a declared packet is remembered, so that two
     * packets of one name in two packages are two packets rather than a repeat.
     */
    private static final String SEPARATOR = ".";

    /**
     * A position inside a schema file: which line a mistake is on and which character of that line
     * it starts at.
     *
     * <p>Both are one-based, because that is what every editor and every compiler shows, and a
     * column counts UTF-16 code units so that it matches what an editor puts a caret at. A schema
     * file is read as {@link Grammar#ENCODING}, so a character outside the basic multilingual plane
     * costs two columns; nothing in this language needs one.
     *
     * <p>This is the location carrier a schema mistake uses, and it is deliberately not one of the
     * framework's existing ones: a {@code Diagnostic} on a {@code CollectedProblems} carries a Java
     * stack frame captured while a protocol is built, and a {@code Messager} diagnostic carries an
     * element {@code javac} resolves a file and a line for. A schema file is neither - nothing
     * compiles it and nothing built a protocol out of it yet - so a position in its text is a value
     * of its own.
     *
     * {@snippet lang=java :
     * Parser.Position position = new Parser.Position(4, 16);
     *
     * position.line();   // 4
     * position.column(); // 16
     * }
     *
     * @param line   the one-based line the mistake is on
     * @param column the one-based character of that line the mistake starts at
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public record Position(int line, int column) {

        /**
         * Creates a position over a line and a column.
         *
         * @param line   the one-based line the mistake is on
         * @param column the one-based character of that line the mistake starts at
         * @throws IllegalArgumentException if either is not greater than zero
         */
        public Position {
            if (line < 1) {
                throw new IllegalArgumentException("A line is one-based, so " + line
                        + " names no line of any file.");
            }
            if (column < 1) {
                throw new IllegalArgumentException("A column is one-based, so " + column
                        + " names no character of any line.");
            }
        }
    }

    /**
     * One mistake a schema file carries: the code that names it, where it is, what is wrong and what
     * to do about it.
     *
     * <p>The code is a constant of
     * {@link de.splatgames.aether.connex.api.diagnostic.Diagnostics} rather than a number invented
     * here, so a developer who searches {@code AC5011} lands on one explanation whichever half of
     * the build reported it. The action is a separate component rather than a second sentence in the
     * description, because a caller rendering a diagnostic decides for itself whether it has room
     * for both.
     *
     * {@snippet lang=java :
     * for (Parser.Problem problem : result.problems()) {
     *     System.err.println(problem.position().line() + ":" + problem.position().column() + ": "
     *             + problem.code().id() + " " + problem.description());
     *     System.err.println("    " + problem.action());
     * }
     * }
     *
     * @param code        the catalog code that names this kind of mistake
     * @param position    where in the schema file the mistake starts
     * @param description what is wrong, as a sentence
     * @param action      what to do about it, as a sentence
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public record Problem(@NotNull DiagnosticCode code,
                          @NotNull Position position,
                          @NotNull String description,
                          @NotNull String action) {

        /**
         * Creates a problem over its code, its position and its two sentences.
         *
         * @param code        the catalog code that names this kind of mistake
         * @param position    where in the schema file the mistake starts
         * @param description what is wrong, as a sentence
         * @param action      what to do about it, as a sentence
         * @throws NullPointerException if any argument is {@code null}
         */
        public Problem {
            Objects.requireNonNull(code, "code");
            Objects.requireNonNull(position, "position");
            Objects.requireNonNull(description, "description");
            Objects.requireNonNull(action, "action");
        }
    }

    /**
     * What a parse answers with: either a schema and no problems, or problems and no schema.
     *
     * <p>Exactly one of the two is present, and the record refuses any other combination. That is
     * what makes a parse a question with an answer rather than a call that might throw: a caller
     * asks whether {@link #schema()} is {@code null} and, if it is, has every mistake the file
     * carries rather than the first one.
     *
     * {@snippet lang=java :
     * Grammar.Schema schema = result.schema();
     * if (schema == null) {
     *     result.problems().forEach(System.err::println);
     *     return;
     * }
     * }
     *
     * @param schema   the schema the file declared, or {@code null} if it carried any mistake
     * @param problems every mistake the file carried, in the order the file carried them, or empty
     * @author Erik Pförtner
     * @since 0.1.0
     */
    public record Result(@Nullable Grammar.Schema schema, @NotNull List<Problem> problems) {

        /**
         * Creates a result over a schema or the problems that prevented one.
         *
         * <p>The list is copied, so a result never shares mutable state with whoever built it.
         *
         * @param schema   the schema the file declared, or {@code null} if it carried any mistake
         * @param problems every mistake the file carried, in the order the file carried them
         * @throws NullPointerException     if the list, or any problem in it, is {@code null}
         * @throws IllegalArgumentException if a schema is present alongside problems, or absent
         *                                  without any
         */
        public Result {
            Objects.requireNonNull(problems, "problems");
            problems = List.copyOf(problems);
            if ((schema == null) == problems.isEmpty()) {
                throw new IllegalArgumentException("A parse answers with a schema or with the "
                        + "problems that prevented one, never with both and never with neither.");
            }
        }
    }

    /**
     * Reads a schema file and answers with the schema it declared or with every mistake it carried.
     *
     * <p>The stream is read as {@link Grammar#ENCODING} and is neither buffered nor closed by this
     * method; a byte sequence that is not valid UTF-8 decodes to a replacement character, which then
     * fails whichever check the word it lands in is subject to and is reported at that word's own
     * position rather than as a separate kind of mistake.
     *
     * <p>Nothing a schema author can write makes this method throw, and nothing they can write makes
     * it exhaust memory either: what a parse reads is bounded by the two maxima and what it retains
     * by {@link #MAX_PROBLEMS_COLLECTED} and by the length a problem quotes a word back at. A file
     * with no readable version marker answers with {@code AC5007} or {@code AC5008} and stops; a
     * file longer than {@code maxLines} answers with {@code AC5021}, a line longer than
     * {@code maxLineCharacters} with {@code AC5022}, and a file carrying more mistakes than one
     * parse reports with {@code AC5023} - all of which also stop, carrying whatever was already
     * found; every other mistake is collected and the parse resumes at the next line.
     *
     * @param source            the file's bytes, read as {@link Grammar#ENCODING}
     * @param maxLines          the largest number of lines this parse accepts, between {@code 1} and
     *                          {@link #LARGEST_MAX_LINES}
     * @param maxLineCharacters the largest number of UTF-16 code units one line may hold, between
     *                          {@code 1} and {@link #LARGEST_MAX_LINE_CHARACTERS}
     * @return the schema the file declared, or every mistake that prevented one
     * @throws NullPointerException     if the stream is {@code null}
     * @throws IllegalArgumentException if either maximum is outside the range this parse accepts
     * @throws IOException              if the stream fails to read
     */
    public static @NotNull Result parse(final @NotNull InputStream source,
                                        final int maxLines,
                                        final int maxLineCharacters) throws IOException {
        Objects.requireNonNull(source, "source");
        requireMaximum("maxLines", maxLines, LARGEST_MAX_LINES);
        requireMaximum("maxLineCharacters", maxLineCharacters, LARGEST_MAX_LINE_CHARACTERS);
        return new Run(new InputStreamReader(source, Grammar.ENCODING), maxLines, maxLineCharacters)
                .read();
    }

    /**
     * Refuses a maximum outside the range a caller may state.
     *
     * <p>This is the caller's mistake rather than the file's, which is why it throws instead of
     * becoming a {@link Problem}: nothing in the schema caused it and no line of the file can be
     * pointed at.
     *
     * @param what    the maximum's own name, for the message
     * @param stated  what the caller stated
     * @param ceiling the largest value this maximum may take
     * @throws IllegalArgumentException if the maximum is below one or above the ceiling
     */
    private static void requireMaximum(final @NotNull String what, final int stated,
                                       final int ceiling) {
        if (stated < 1 || stated > ceiling) {
            throw new IllegalArgumentException(Article.of(what) + " is between 1 and " + ceiling
                    + ", but " + stated + " was stated.");
        }
    }

    /**
     * Never instantiated: a parse is a call rather than an object, and every value it answers with
     * is immutable.
     */
    private Parser() {
    }

    /**
     * One parse of one source: the state a schema file is read into, and the reading itself.
     *
     * <p>{@link Parser} has no state, so everything a parse accumulates lives here for the length of
     * one call. What the class is responsible for is narrow after the split: reading declarations and
     * refusing mistakes. How a line is read is {@link LineReader}'s, how a line is split is
     * {@link Word}'s, how text is quoted back is {@link QuotedText}'s, what a version marker looks
     * like is {@link VersionMarker}'s, and what a half-read packet holds is {@link PendingPacket}'s.
     *
     * <p>Every diagnostic code this parser spends is read in this class and nowhere else, which is
     * what keeps one number findable in one place.
     */
    private static final class Run {

        /**
         * Every mistake found so far, in the order the file carries them.
         */
        private final List<Problem> problems = new ArrayList<>();

        /**
         * Every packet whose declaration turned out complete, in the order the file declares them.
         */
        private final List<Grammar.Packet> packets = new ArrayList<>();

        /**
         * Every packet already declared, as {@code package.Name}, so a repeat is refused rather than
         * generating two files claiming one path.
         */
        private final Set<String> packetKeys = new HashSet<>();

        /**
         * Where the file's lines come from, and what enforces the line-length maximum.
         */
        private final LineReader lines;

        /**
         * The most lines this parse reads before refusing the file for its length.
         */
        private final int maxLines;

        /**
         * The line-length maximum, held here as well because the refusal names it.
         */
        private final int maxLineCharacters;

        /**
         * The package every packet below is attributed to, or {@code null} where none is in force.
         */
        private @Nullable String currentPackage;

        /**
         * The packet component lines are being read into, or {@code null} between packets.
         */
        private @Nullable PendingPacket open;

        /**
         * Whether the parse has answered as many problems as it reports and is no longer reading.
         */
        private boolean stopped;

        /**
         * Whether the package line in force was itself refused, which silences the packets under it.
         */
        private boolean packageRefused;

        /**
         * Prepares one parse over one source.
         *
         * @param source            the decoded characters of the file
         * @param maxLines          the most lines this parse reads
         * @param maxLineCharacters the longest line it accepts
         */
        private Run(final @NotNull Reader source, final int maxLines, final int maxLineCharacters) {
            this.lines = new LineReader(source, maxLineCharacters);
            this.maxLines = maxLines;
            this.maxLineCharacters = maxLineCharacters;
        }

        /**
         * Reads the whole file and answers with a schema or with every mistake it carries.
         *
         * <p>A line is the unit of recovery, so a mistake costs its own line and nothing after it.
         * Three things end the reading early instead: the file having no readable version marker, a
         * line past the maximum length, and a file past the maximum number of lines. Each of those
         * makes everything after it meaningless rather than merely wrong.
         *
         * @return the result of the parse
         * @throws IOException if the source could not be read
         */
        private @NotNull Result read() throws IOException {
            final Grammar.Version version = marker();
            if (version == null) {
                return refused();
            }
            int number = 1;
            while (true) {
                final LineReader.Reading reading = this.lines.next();
                if (reading == LineReader.Reading.END) {
                    break;
                }
                if (reading == LineReader.Reading.OVER_LENGTH) {
                    reportLineTooLong(number + 1);
                    break;
                }
                number++;
                if (number > this.maxLines) {
                    report(Diagnostics.SCHEMA_FILE_HAS_TOO_MANY_LINES, number, 1,
                            "This schema file has more than " + this.maxLines + " lines, which is "
                                    + "the maximum this parse was given.",
                            "Split the schema across several files, or parse it with a larger "
                                    + "maximum if this file is genuinely that long.");
                    break;
                }
                declaration(this.lines.line(), number);
                if (this.stopped) {
                    break;
                }
            }
            close();
            if (this.problems.isEmpty()) {
                return new Result(new Grammar.Schema(version, this.packets), List.of());
            }
            return refused();
        }

        /**
         * Reads the version marker, or refuses the file.
         *
         * <p>Two refusals rather than one, because a file written for a later release and a file that
         * is not a schema at all get different advice. An empty file takes the second: its first line
         * is nothing, and nothing is not a marker.
         *
         * @return the version, or {@code null} if the file was refused
         * @throws IOException if the source could not be read
         */
        private @Nullable Grammar.Version marker() throws IOException {
            final LineReader.Reading reading = this.lines.next();
            if (reading == LineReader.Reading.OVER_LENGTH) {
                reportLineTooLong(1);
                return null;
            }
            final String first = reading == LineReader.Reading.END ? "" : this.lines.line();
            final Grammar.Version version = Grammar.Version.forMarker(first);
            if (version != null) {
                return version;
            }
            if (VersionMarker.namesAVersionOfThisFormat(first)) {
                report(Diagnostics.SCHEMA_VERSION_HAS_NO_READER, 1, 1,
                        "This file's first line names a schema format version this release has no "
                                + "reader for: \"" + QuotedText.quoted(first) + "\".",
                        "Write the file against a version this release reads, or build against a "
                                + "release that reads the version it was written for.");
            } else {
                report(Diagnostics.SCHEMA_FILE_HAS_NO_VERSION_MARKER, 1, 1,
                        "A schema file's first line is its version marker, and this file's first "
                                + "line is not one: \"" + QuotedText.quoted(first) + "\".",
                        "Make the first line read \"" + Grammar.Version.V1.marker()
                                + "\", with no leading space and no byte order mark.");
            }
            return null;
        }

        /**
         * Reports that a line reached the maximum length, at the column the limit was reached.
         */
        private void reportLineTooLong(final int number) {
            report(Diagnostics.SCHEMA_LINE_IS_TOO_LONG, number, this.maxLineCharacters + 1,
                    "Line " + number + " is longer than " + this.maxLineCharacters + " characters, "
                            + "which is the maximum this parse was given.",
                    "Shorten the line: this language declares one packet or one component per line "
                            + "and needs no long ones.");
        }

        /**
         * Answers with the problems collected so far and no schema.
         */
        private @NotNull Result refused() {
            return new Result(null, this.problems);
        }

        /**
         * Reads one line as a declaration, or recognizes it as nothing.
         *
         * <p>A blank line and a comment are nothing, and neither is refused: this language is written
         * by hand and a file that cannot be spaced out or annotated is a worse one.
         */
        private void declaration(final @NotNull String text, final int number) {
            final List<Word> words = Word.split(text);
            if (words.isEmpty() || words.getFirst().text().charAt(0) == COMMENT_MARK) {
                return;
            }
            final Word first = words.getFirst();
            if (VersionMarker.isAVersionMarkerLine(words)) {
                report(Diagnostics.SCHEMA_SECOND_VERSION_MARKER, number, first.column(),
                        "A version marker is a schema file's first line and this line is a second "
                                + "one, so this file is two schemas rather than one.",
                        "Parse each schema on its own, or delete the marker line that begins the "
                                + "second one if the two were meant to be one file.");
                return;
            }
            switch (first.text()) {
                case KEYWORD_PACKAGE -> packageDeclaration(words, number);
                case KEYWORD_PACKET -> packetDeclaration(words, number);
                case KEYWORD_SCALAR -> scalarDeclaration(words, number);
                case KEYWORD_TEXT -> textDeclaration(words, number);
                case KEYWORD_BYTES -> bytesDeclaration(words, number);
                case KEYWORD_REPEATED -> repeatedDeclaration(words, number);
                default -> unknownKeyword(first, number);
            }
        }

        /**
         * Reads the second word of a {@code repeated} line to decide which repetition it declares.
         *
         * <p>The keyword is two words rather than three keywords because the three repetitions differ
         * only in what they repeat, and a language that spelled them {@code repeatedscalar} would be
         * one a reader has to learn rather than one they can guess.
         */
        private void repeatedDeclaration(final @NotNull List<Word> words, final int number) {
            if (words.size() < 2) {
                wrongWordCount(words, number, "repeated scalar, repeated text or repeated bytes");
                return;
            }
            final Word shape = words.get(1);
            switch (shape.text()) {
                case KEYWORD_SCALAR -> repeatedScalarDeclaration(words, number);
                case KEYWORD_TEXT -> repeatedTextDeclaration(words, number);
                case KEYWORD_BYTES -> repeatedBytesDeclaration(words, number);
                default -> unknownKeyword(shape, number);
            }
        }

        /**
         * Reports a word that begins no declaration this language has.
         */
        private void unknownKeyword(final @NotNull Word word, final int number) {
            report(Diagnostics.SCHEMA_DECLARATION_KEYWORD_UNKNOWN, number, word.column(),
                    "\"" + QuotedText.quoted(word.text()) + "\" begins no declaration this language "
                            + "has." + QuotedText.unreadableCharacterNote(word),
                    "Begin the line with package, packet, scalar, text, bytes or repeated, or "
                            + "with # to make it a comment.");
        }

        /**
         * Reports a declaration written with a number of words no form of it takes.
         *
         * @param expected the forms it does take, written out for the action line
         */
        private void wrongWordCount(final @NotNull List<Word> words, final int number,
                                    final @NotNull String expected) {
            report(Diagnostics.SCHEMA_DECLARATION_WORD_COUNT_WRONG, number,
                    words.getFirst().column(),
                    "This declaration states " + words.size()
                            + (words.size() == 1 ? " word" : " words")
                            + ", which no form of it takes.",
                    "Write it as: " + expected + ".");
        }

        /**
         * Reads a {@code package} line, putting a package in force for every packet below it.
         *
         * <p>A package line that is refused takes the previous one out of force with it. Leaving the
         * previous package in force attributes every packet below to a package the author replaced,
         * which reports a second mistake - a name declared twice, naming a package the file never
         * repeats - for the one mistake the author made. A packet under a refused package line is
         * therefore left unattached and silent: this language reports one diagnostic per mistake.
         */
        private void packageDeclaration(final @NotNull List<Word> words, final int number) {
            close();
            this.currentPackage = null;
            this.packageRefused = true;
            if (words.size() != 2) {
                wrongWordCount(words, number, "package <dotted name>");
                return;
            }
            if (qualifiedName(words.get(1), number, "package name")) {
                this.currentPackage = words.get(1).text();
                this.packageRefused = false;
            }
        }

        /**
         * Reads a {@code packet} line, closing whatever packet was open and opening this one.
         *
         * <p>The packet is opened before its words are checked, so that component lines under a
         * refused packet line attach to something and are read rather than each reporting that they
         * have nothing to attach to.
         *
         * <p>The phase and the direction are read even when the name was refused, because all three
         * are mistakes the author can fix in one pass.
         */
        private void packetDeclaration(final @NotNull List<Word> words, final int number) {
            close();
            final PendingPacket packet = new PendingPacket();
            this.open = packet;
            if (words.size() != 4) {
                wrongWordCount(words, number, "packet <name> <phase> <direction>");
                return;
            }
            if (this.currentPackage != null) {
                packet.packageName(this.currentPackage);
            } else if (!this.packageRefused) {
                reportNothingToAttachTo(words.getFirst(), number,
                        "This packet is declared before any package line, so nothing says which "
                                + "package a generator would write its codec into.",
                        "Write a package line above it, such as \"package com.example.protocol\".");
            }
            final String name = typeName(words.get(1), number);
            packet.phase(phase(words.get(2), number));
            packet.direction(direction(words.get(3), number));
            if (name == null || packet.packageName() == null) {
                return;
            }
            if (this.packetKeys.add(packet.packageName() + SEPARATOR + name)) {
                packet.name(name);
                return;
            }
            reportDeclaredTwice(words.get(1), number,
                    "Packet " + QuotedText.quoted(name) + " is declared twice in package "
                            + QuotedText.quoted(packet.packageName())
                            + ", which would generate two files claiming one path.",
                    "Rename one of the two packets, or declare it in a different package.");
        }

        /**
         * Reads a {@code scalar} line.
         */
        private void scalarDeclaration(final @NotNull List<Word> words, final int number) {
            final PendingPacket packet = openPacket(words.getFirst(), number);
            if (packet == null) {
                return;
            }
            if (words.size() < 3 || words.size() > 4) {
                wrongWordCount(words, number, "scalar <name> <encoding> [<enum type>]");
                return;
            }
            final String name = componentName(words.get(1), number, packet);
            final Wire.Encoding encoding = encoding(words.get(2), number);
            final boolean typed = enumTypeStatedCorrectly(words, 3, encoding, number);
            if (name == null || encoding == null || !typed) {
                return;
            }
            packet.add(new Grammar.Component.Scalar(name, encoding, enumTypeOf(words, 3)));
        }

        /**
         * Reads a {@code text} line.
         */
        private void textDeclaration(final @NotNull List<Word> words, final int number) {
            final PendingPacket packet = openPacket(words.getFirst(), number);
            if (packet == null) {
                return;
            }
            if (words.size() != 3) {
                wrongWordCount(words, number, "text <name> <max bytes>");
                return;
            }
            final String name = componentName(words.get(1), number, packet);
            final int maxBytes = bound(words.get(2), number, "max bytes");
            if (name == null || maxBytes < 0) {
                return;
            }
            packet.add(new Grammar.Component.Text(name, maxBytes));
        }

        /**
         * Reads a {@code bytes} line.
         */
        private void bytesDeclaration(final @NotNull List<Word> words, final int number) {
            final PendingPacket packet = openPacket(words.getFirst(), number);
            if (packet == null) {
                return;
            }
            if (words.size() != 3) {
                wrongWordCount(words, number, "bytes <name> <max length>");
                return;
            }
            final String name = componentName(words.get(1), number, packet);
            final int maxLength = bound(words.get(2), number, "max length");
            if (name == null || maxLength < 0) {
                return;
            }
            packet.add(new Grammar.Component.ByteArray(name, maxLength));
        }

        /**
         * Reads a {@code repeated scalar} line.
         */
        private void repeatedScalarDeclaration(final @NotNull List<Word> words, final int number) {
            final PendingPacket packet = openPacket(words.getFirst(), number);
            if (packet == null) {
                return;
            }
            if (words.size() < 5 || words.size() > 6) {
                wrongWordCount(words, number,
                        "repeated scalar <name> <max elements> <encoding> [<enum type>]");
                return;
            }
            final String name = componentName(words.get(2), number, packet);
            final int maxElements = bound(words.get(3), number, "max elements");
            final Wire.Encoding encoding = encoding(words.get(4), number);
            final boolean typed = enumTypeStatedCorrectly(words, 5, encoding, number);
            if (name == null || maxElements < 0 || encoding == null || !typed
                    || !reserveDerivedLocals(words.get(2), number, packet, name)) {
                return;
            }
            packet.add(new Grammar.Component.RepeatedScalar(name, maxElements, encoding,
                    enumTypeOf(words, 5)));
        }

        /**
         * Reads a {@code repeated text} line.
         */
        private void repeatedTextDeclaration(final @NotNull List<Word> words, final int number) {
            final PendingPacket packet = openPacket(words.getFirst(), number);
            if (packet == null) {
                return;
            }
            if (words.size() != 5) {
                wrongWordCount(words, number, "repeated text <name> <max elements> <max bytes>");
                return;
            }
            final String name = componentName(words.get(2), number, packet);
            final int maxElements = bound(words.get(3), number, "max elements");
            final int maxBytes = bound(words.get(4), number, "max bytes");
            if (name == null || maxElements < 0 || maxBytes < 0
                    || !reserveDerivedLocals(words.get(2), number, packet, name)) {
                return;
            }
            packet.add(new Grammar.Component.RepeatedText(name, maxElements, maxBytes));
        }

        /**
         * Reads a {@code repeated bytes} line.
         */
        private void repeatedBytesDeclaration(final @NotNull List<Word> words, final int number) {
            final PendingPacket packet = openPacket(words.getFirst(), number);
            if (packet == null) {
                return;
            }
            if (words.size() != 5) {
                wrongWordCount(words, number, "repeated bytes <name> <max elements> <max length>");
                return;
            }
            final String name = componentName(words.get(2), number, packet);
            final int maxElements = bound(words.get(3), number, "max elements");
            final int maxLength = bound(words.get(4), number, "max length");
            if (name == null || maxElements < 0 || maxLength < 0
                    || !reserveDerivedLocals(words.get(2), number, packet, name)) {
                return;
            }
            packet.add(new Grammar.Component.RepeatedByteArray(name, maxElements, maxLength));
        }

        /**
         * Answers with the packet a component line attaches to, or refuses the line.
         *
         * @return the open packet, or {@code null} if there is none and the line was refused
         */
        private @Nullable PendingPacket openPacket(final @NotNull Word first, final int number) {
            if (this.open != null) {
                return this.open;
            }
            reportNothingToAttachTo(first, number,
                    "A component is declared before any packet line, so nothing says which packet "
                            + "reads it.",
                    "Write a packet line above it, such as \"packet Hello login TO_ACCEPTOR\".");
            return null;
        }

        /**
         * Closes whatever packet is open, keeping it only if its declaration ever became complete.
         *
         * <p>Called from the two lines that end a packet and once more at the end of the file, which
         * is the third way a packet ends.
         */
        private void close() {
            final PendingPacket packet = this.open;
            this.open = null;
            if (packet == null) {
                return;
            }
            final Grammar.Packet built = packet.buildOrNull();
            if (built != null) {
                this.packets.add(built);
            }
        }

        /**
         * Reads a component's name, or refuses it.
         *
         * <p>Four ways for a name to be refused, in the order a reader would try them: it is not an
         * identifier, it is the local the generated decode keeps for its own buffer parameter, it is
         * a local derived from a repeated component above it, or it is already declared.
         *
         * <p>The action no longer ends in the reserved name itself. It cannot: how a generated method
         * spells a local it reserves is the generator's to change, and the model publishes the
         * question rather than the spelling. Nothing is lost, because this refusal only fires on a
         * name that is that spelling and the description already quotes back the word the author
         * wrote.
         *
         * @return the name, or {@code null} if it was refused
         */
        private @Nullable String componentName(final @NotNull Word word, final int number,
                                               final @NotNull PendingPacket packet) {
            final String name = word.text();
            if (!Grammar.isIdentifier(name)) {
                reportNotAnIdentifier(word, number, "component name");
                return null;
            }
            if (!Grammar.isUsableComponentName(name)) {
                reportReservedByGenerator(word, number,
                        "Component " + QuotedText.quoted(name) + " is named the local the generated "
                                + "decode method reserves for its own buffer parameter.",
                        "Rename the component to anything else.");
                return null;
            }
            if (packet.isDerivedFromARepeatedComponentAbove(name)) {
                reportReservedByGenerator(word, number,
                        "Component " + QuotedText.quoted(name) + " is named the count or index local "
                                + "the generated decode derives for a repeated component declared "
                                + "above it.",
                        "Rename the component, or rename the repeated component whose derived "
                                + "local it collides with.");
                return null;
            }
            if (packet.declare(name)) {
                return name;
            }
            reportDeclaredTwice(word, number,
                    "Component " + QuotedText.quoted(name) + " is declared twice in one packet, "
                            + "which the generated decode cannot declare as two locals of one name.",
                    "Rename one of the two components.");
            return null;
        }

        /**
         * Takes the locals a repeated component derives, or refuses it for colliding with a name
         * declared above.
         *
         * <p>The position stays on this repeated component's own name, because that is the
         * declaration whose arrival created the collision, and the quoted name is a component one of
         * the lines above - so the sentence says "declared above it" rather than leaving a reader to
         * look for the quoted word at the caret.
         *
         * @return whether the locals were free to take
         */
        private boolean reserveDerivedLocals(final @NotNull Word word, final int number,
                                             final @NotNull PendingPacket packet,
                                             final @NotNull String name) {
            final String declared = packet.firstDeclaredNameDerivedFrom(name);
            if (declared != null) {
                reportReservedByGenerator(word, number,
                        "The generated decode derives a count and an index local from this "
                                + "repeated component's name, and " + QuotedText.quoted(declared)
                                + ", declared above it, is one of them.",
                        "Rename this component, or rename the component whose name collides "
                                + "with the local derived from it.");
                return false;
            }
            packet.markRepeated(name);
            return true;
        }

        /**
         * Reads a packet's name, or refuses it.
         *
         * <p>The five restricted words are listed in the refusal, and what they are is why. They are a
         * fact about the Java language rather than a rule this project made up: {@code javac} refuses
         * each of them at a type declaration whether or not anything here repeats it, so naming them
         * promises nothing that could later be taken back. The three names the generator keeps for its
         * own locals stay unpublished for the opposite reason - those are a rendering decision, and a
         * developer who read them would be reading a shape nobody has committed to.
         *
         * <p>The ordering and the separator are decided here rather than by the model, because how a
         * sentence lists five words is the sentence's business.
         *
         * @return the name, or {@code null} if it was refused
         */
        private @Nullable String typeName(final @NotNull Word word, final int number) {
            final String name = word.text();
            if (!Grammar.isIdentifier(name)) {
                reportNotAnIdentifier(word, number, "packet name");
                return null;
            }
            if (Grammar.isUsableTypeName(name)) {
                return name;
            }
            report(Diagnostics.SCHEMA_PACKET_NAME_RESERVED_AT_A_TYPE, number, word.column(),
                    "A packet becomes a Java type, and \"" + QuotedText.quoted(name) + "\" is one of "
                            + "the words Java reserves at a type declaration even though it is a "
                            + "usable identifier everywhere else: "
                            + Grammar.restrictedTypeNames().stream().sorted()
                                    .collect(Collectors.joining(", ")) + ".",
                    "Name the packet a word Java does not reserve at a type declaration.");
            return null;
        }

        /**
         * Checks a dotted name, refusing the first segment that is not a Java identifier.
         *
         * <p>The column is advanced segment by segment so the caret lands on the segment that is
         * wrong rather than on the start of the whole name.
         *
         * @param what the kind of name, for the sentence
         * @return whether every segment is an identifier
         */
        private boolean qualifiedName(final @NotNull Word word, final int number,
                                      final @NotNull String what) {
            final String value = word.text();
            int offset = 0;
            for (final String segment : value.split("\\.", -1)) {
                if (!Grammar.isIdentifier(segment)) {
                    reportNotAnIdentifier(new Word(segment, word.column() + offset), number,
                            Article.of(what) + " is a dotted sequence of Java identifiers, and \""
                                    + QuotedText.quoted(segment) + "\" in \""
                                    + QuotedText.quoted(value) + "\" is not one.",
                            "Spell every segment as a Java identifier: a letter, a digit, an "
                                    + "underscore or a dollar sign, not starting with a digit and "
                                    + "not a Java keyword.");
                    return false;
                }
                offset += segment.length() + 1;
            }
            return true;
        }

        /**
         * Reports a word that has to be a Java identifier and is not.
         *
         * @param what the kind of name, for the sentence
         */
        private void reportNotAnIdentifier(final @NotNull Word word, final int number,
                                           final @NotNull String what) {
            reportNotAnIdentifier(word, number,
                    Article.of(what) + " is written as a Java identifier, and \""
                            + QuotedText.quoted(word.text()) + "\" is not one.",
                    "Spell it as a Java identifier: a letter, a digit, an underscore or a dollar "
                            + "sign, not starting with a digit and not a Java keyword.");
        }

        /**
         * Reads a stated maximum, or refuses it.
         *
         * <p>A maximum is spelled strictly before it is read, so that one value has one spelling in a
         * schema. {@link Integer#parseInt(String)} accepts a leading plus, leading zeros and the
         * decimal digits of any script, which would let {@code "+16"}, {@code "0016"} and three other
         * numeral systems all reach one node as 16 while the rule the failure is reported against
         * calls none of them decimal. Past the spelling, the only thing left for a number to be wrong
         * about is its size.
         *
         * @param element the maximum's own name, for the sentence
         * @return the maximum, or {@code -1} if it was refused
         */
        private int bound(final @NotNull Word word, final int number,
                          final @NotNull String element) {
            final String text = word.text();
            if (!isDecimal(text)) {
                report(Diagnostics.SCHEMA_MAXIMUM_IS_NOT_A_NUMBER, number, word.column(),
                        "A " + element + " is written as a decimal integer, and \""
                                + QuotedText.quoted(text) + "\" is not one.",
                        "State the maximum as a plain decimal number between 1 and "
                                + Grammar.LARGEST_BOUND + ", with no sign, no leading zero and no "
                                + "digits from another numeral system.");
                return -1;
            }
            final int stated;
            try {
                stated = Integer.parseInt(text);
            } catch (final NumberFormatException tooLarge) {
                reportBoundOutOfRange(word, number, element, text);
                return -1;
            }
            if (Grammar.isBoundInRange(stated)) {
                return stated;
            }
            reportBoundOutOfRange(word, number, element, text);
            return -1;
        }

        /**
         * Reports a maximum outside the range a length- or count-prefixed read can use.
         */
        private void reportBoundOutOfRange(final @NotNull Word word, final int number,
                                           final @NotNull String element,
                                           final @NotNull String text) {
            report(Diagnostics.SCHEMA_MAXIMUM_OUT_OF_RANGE, number, word.column(),
                    "The " + element + " stated here is " + QuotedText.quoted(text) + ", which is "
                            + "outside the range a length- or count-prefixed read can use.",
                    "State a maximum between 1 and " + Grammar.LARGEST_BOUND + ", chosen for what "
                            + "this component is worth allocating for.");
        }

        /**
         * Returns whether text is a decimal integer as this language spells one.
         *
         * <p>ASCII digits, an optional leading minus so that a negative maximum is refused for its
         * size rather than for its spelling, and no leading zero on a number with more than one digit.
         */
        private static boolean isDecimal(final @NotNull String text) {
            final int start = text.startsWith("-") ? 1 : 0;
            if (text.length() == start) {
                return false;
            }
            for (int index = start; index < text.length(); index++) {
                if (text.charAt(index) < '0' || text.charAt(index) > '9') {
                    return false;
                }
            }
            return text.length() - start == 1 || text.charAt(start) != '0';
        }

        /**
         * Reads a word as the name of a {@link Wire.Encoding} constant, or refuses it.
         *
         * <p>Matched against the constants themselves rather than against a list held here, which is
         * what makes a constant added to that enumeration a word this language spells without editing
         * this file.
         *
         * @return the encoding, or {@code null} if the word names none
         */
        private @Nullable Wire.Encoding encoding(final @NotNull Word word, final int number) {
            for (final Wire.Encoding candidate : Wire.Encoding.values()) {
                if (candidate.name().equals(word.text())) {
                    return candidate;
                }
            }
            reportNamesNoConstant(word, number,
                    "\"" + QuotedText.quoted(word.text()) + "\" names no wire encoding this "
                            + "framework has." + QuotedText.unreadableCharacterNote(word),
                    "Write the name of a Wire.Encoding constant, such as VAR_INT, INT or "
                            + "ENUM_ORDINAL.");
            return null;
        }

        /**
         * Reads a word as the name of a {@link PacketDirection} constant, or refuses it.
         *
         * @return the direction, or {@code null} if the word names none
         */
        private @Nullable PacketDirection direction(final @NotNull Word word, final int number) {
            for (final PacketDirection candidate : PacketDirection.values()) {
                if (candidate.name().equals(word.text())) {
                    return candidate;
                }
            }
            reportNamesNoConstant(word, number,
                    "\"" + QuotedText.quoted(word.text()) + "\" names no packet direction this "
                            + "framework has." + QuotedText.unreadableCharacterNote(word),
                    "Write TO_ACCEPTOR for a packet the acceptor reads, or TO_INITIATOR for one "
                            + "the initiator reads.");
            return null;
        }

        /**
         * Reads a word as a phase name, or refuses it.
         *
         * <p>Asked of {@link PhaseId#of(String)} rather than re-implemented, so one rule decides what
         * a phase name is in a schema and in an annotation alike.
         *
         * @return the phase, or {@code null} if the word names none
         */
        private @Nullable PhaseId phase(final @NotNull Word word, final int number) {
            try {
                return PhaseId.of(word.text());
            } catch (final IllegalArgumentException refused) {
                report(Diagnostics.SCHEMA_PHASE_INVALID, number, word.column(),
                        "\"" + QuotedText.quoted(word.text()) + "\" is not a phase name this "
                                + "framework accepts: "
                                + QuotedText.quoted(String.valueOf(refused.getMessage())),
                        "Choose a phase name that is non-empty and free of whitespace, control "
                                + "characters, format characters and unpaired surrogates.");
                return null;
            }
        }

        /**
         * Returns the enum type a declaration states, or {@code null} where it states none.
         */
        private @Nullable String enumTypeOf(final @NotNull List<Word> words, final int index) {
            return words.size() > index ? words.get(index).text() : null;
        }

        /**
         * Checks that an enum type is stated exactly where one belongs.
         *
         * <p>One encoding takes an enum type and every other refuses one, which is two refusals with
         * one code: a missing type on {@code ENUM_ORDINAL} and a stated type on anything else.
         *
         * @param index    where in the line the enum type would be
         * @param encoding the encoding already read, or {@code null} if that word was refused
         * @return whether the declaration states an enum type correctly
         */
        private boolean enumTypeStatedCorrectly(final @NotNull List<Word> words, final int index,
                                                final @Nullable Wire.Encoding encoding,
                                                final int number) {
            if (encoding == null) {
                return false;
            }
            final boolean stated = words.size() > index;
            if (encoding == Wire.Encoding.ENUM_ORDINAL) {
                if (stated) {
                    return qualifiedName(words.get(index), number, "enum type");
                }
                reportEnumTypeStatedWrongly(words.get(index - 1), number,
                        "ENUM_ORDINAL renders readEnum(<type>.class), and this declaration names no "
                                + "enum type for it to read.",
                        "Add the enum's fully qualified name as the last word of the declaration.");
                return false;
            }
            if (!stated) {
                return true;
            }
            reportEnumTypeStatedWrongly(words.get(index), number,
                    "Only a component encoded as ENUM_ORDINAL names an enum type, and this one is "
                            + "encoded as " + encoding.name() + ".",
                    "Remove the enum type, or encode the component as ENUM_ORDINAL if that is what "
                            + "it carries.");
            return false;
        }

        /**
         * Reports a name that is not a Java identifier.
         *
         * <p>One raiser per code, because a code reported from two places is a code a reader has to
         * find twice. The wording differs between the paths that share one of these and the number
         * does not, which is what these six methods hold: the code is written once and the sentences
         * travel to it.
         */
        private void reportNotAnIdentifier(final @NotNull Word word, final int number,
                                           final @NotNull String description,
                                           final @NotNull String action) {
            report(Diagnostics.SCHEMA_NAME_IS_NOT_AN_IDENTIFIER, number, word.column(),
                    description + QuotedText.unreadableCharacterNote(word), action);
        }

        /**
         * Reports a name the generated decode has already taken for a local.
         */
        private void reportReservedByGenerator(final @NotNull Word word, final int number,
                                               final @NotNull String description,
                                               final @NotNull String action) {
            report(Diagnostics.SCHEMA_COMPONENT_NAME_RESERVED_BY_GENERATOR, number, word.column(),
                    description, action);
        }

        /**
         * Reports a word that has to name a constant of this framework and names none.
         */
        private void reportNamesNoConstant(final @NotNull Word word, final int number,
                                           final @NotNull String description,
                                           final @NotNull String action) {
            report(Diagnostics.SCHEMA_WORD_NAMES_NO_CONSTANT, number, word.column(), description,
                    action);
        }

        /**
         * Reports an enum type stated where none belongs, or missing where one does.
         */
        private void reportEnumTypeStatedWrongly(final @NotNull Word word, final int number,
                                                 final @NotNull String description,
                                                 final @NotNull String action) {
            report(Diagnostics.SCHEMA_ENUM_TYPE_STATED_WRONGLY, number, word.column(), description,
                    action);
        }

        /**
         * Reports a declaration that needs an enclosing one and has none above it.
         */
        private void reportNothingToAttachTo(final @NotNull Word word, final int number,
                                             final @NotNull String description,
                                             final @NotNull String action) {
            report(Diagnostics.SCHEMA_DECLARATION_HAS_NOTHING_TO_ATTACH_TO, number, word.column(),
                    description, action);
        }

        /**
         * Reports a name declared a second time where one is allowed.
         */
        private void reportDeclaredTwice(final @NotNull Word word, final int number,
                                         final @NotNull String description,
                                         final @NotNull String action) {
            report(Diagnostics.SCHEMA_NAME_DECLARED_TWICE, number, word.column(), description,
                    action);
        }

        /**
         * Collects one problem, and stops the parse once as many have been collected as it reports.
         *
         * <p>Every problem is retained until the parse answers, and a problem quotes text out of the
         * file, so the list is what a crafted file grows rather than the file itself: one mistake per
         * line, a line per allowed line, and nothing bounding the product of the two maxima. The last
         * slot is spent saying that the parse stopped, so the answer is never a partial list that
         * looks whole.
         *
         * @param code        the code, read from the catalog here rather than held in a field
         * @param line        the one-based line the mistake is on
         * @param column      the one-based column the mistake is at
         * @param description what is wrong, as a finished sentence
         * @param action      what to do about it, as a finished sentence
         */
        private void report(final @NotNull DiagnosticCode code, final int line, final int column,
                            final @NotNull String description, final @NotNull String action) {
            if (this.stopped) {
                return;
            }
            if (this.problems.size() == MAX_PROBLEMS_COLLECTED - 1) {
                this.stopped = true;
                this.problems.add(new Problem(Diagnostics.SCHEMA_HAS_TOO_MANY_PROBLEMS,
                        new Position(line, column),
                        "This schema file carries more than " + (MAX_PROBLEMS_COLLECTED - 1)
                                + " mistakes, which is as many as one parse reports.",
                        "Fix the mistakes reported above and parse again; the rest of the file has "
                                + "not been read."));
                return;
            }
            this.problems.add(new Problem(code, new Position(line, column), description, action));
        }
    }
}
