package de.splatgames.aether.connex.api.diagnostic;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Something that can write out everything it holds, in full, for a person who is reading rather
 * than a machine that is parsing.
 *
 * <p>This is the difference between a user reading the framework's source to find out what a
 * definition declares and a user asking the definition. {@link Object#toString()} answers the same
 * question in the width of a log line, which means it answers it with counts; {@link #describe()}
 * answers it with the lists, over as many lines as the lists take. The two are not alternatives and
 * an implementation publishes both: a type whose {@code toString} already renders a summary uses
 * that summary as the first line of its description, so that there is one spelling of the summary
 * in the framework rather than one per renderer.
 *
 * <h2>A description is returned, never printed</h2>
 *
 * <p>Nothing here writes to a stream, a console or a log. A description is a {@link String} the
 * caller decides what to do with, which is what lets the same call serve a log line, a test
 * assertion and a support ticket. A caller that wants it on a console prints it itself.
 *
 * <h2>The layout, which every implementation shares</h2>
 *
 * <p>{@link Description} is the layout, and an implementation builds its description through it
 * rather than by writing separators of its own. Three levels, no more:
 *
 * <ul>
 *   <li>the <em>headline</em>, one line, saying what the thing is;</li>
 *   <li>an <em>entry</em>, indented two spaces, one per part of it;</li>
 *   <li>a <em>detail</em>, indented four spaces, belonging to the entry above it.</li>
 * </ul>
 *
 * <p>Lines are separated by {@code \n} rather than by the platform's own separator, and the last
 * line carries none. A description that changed shape with the operating system could not be
 * asserted against, and asserting against it is most of what it is for.
 *
 * <h2>What an implementation promises</h2>
 *
 * <p>That the same state renders the same text, and that the order it renders in is written down in
 * the implementation's own documentation rather than left to whatever a map iterated in. A
 * description assembled from a {@link java.util.HashMap} in iteration order is not a description
 * anything can assert against, and it produces a test that passes until a rebuild reorders it.
 *
 * <h2>Performance</h2>
 *
 * <p>A description allocates a line per part and is built on demand. It is diagnostic output: call
 * it when a person is going to read it, never on the path a packet takes.
 *
 * {@snippet lang=java :
 * final class Gate implements Describable {
 *
 *     @Override
 *     public String toString() {
 *         return "Gate[open, 2 checks]";
 *     }
 *
 *     @Override
 *     public String describe() {
 *         return Describable.Description.of(toString())
 *                 .entry("checks, in the order they run:")
 *                 .detail("the peer offered a certificate")
 *                 .detail("the certificate names this host")
 *                 .render();
 *     }
 * }
 *
 * new Gate().describe();
 * // Gate[open, 2 checks]
 * //   checks, in the order they run:
 * //     the peer offered a certificate
 * //     the certificate names this host
 * }
 *
 * @author Erik Pförtner
 * @see de.splatgames.aether.connex.api.registry.Protocol#describe()
 * @since 0.1.0
 */
public interface Describable {

    /**
     * Returns everything this holds, over as many lines as it takes, laid out the way
     * {@link Description} lays a description out.
     *
     * <p>The same state renders the same text, so a test may assert the whole string. What order
     * the parts come out in is part of the answer and is written down by whichever type implements
     * this, never inferred from a run.
     *
     * @return the description, never blank, with no trailing line separator
     */
    @NotNull String describe();

    /**
     * The layout of a description, and the only place it is written down.
     *
     * <p>A headline, then entries under it, then details under those. Two spaces of indentation per
     * level, {@code \n} between lines, nothing after the last one. An implementation of
     * {@link Describable} builds its text through this rather than assembling separators itself,
     * which is what makes two descriptions from two modules the same shape rather than two shapes
     * that happen to agree today.
     *
     * <p>Every part is a finished line of prose the caller composes: this decides where a line goes
     * and never what is in it.
     *
     * <h2>Thread safety</h2>
     *
     * <p>Mutable and not safe to share. A description is built by one thread, rendered, and thrown
     * away; nothing here is a field worth holding.
     *
     * {@snippet lang=java :
     * String text = Describable.Description.of("Ledger[2 accounts]")
     *         .entry("accounts, in name order:")
     *         .detail("\"alice\" holds 3")
     *         .detail("\"bob\" holds 0")
     *         .render();
     *
     * // Ledger[2 accounts]
     * //   accounts, in name order:
     * //     "alice" holds 3
     * //     "bob" holds 0
     * }
     *
     * @author Erik Pförtner
     * @since 0.1.0
     */
    final class Description {

        /**
         * What separates two lines. Fixed rather than taken from the platform, so that a
         * description asserted against on one operating system is the same string on another.
         */
        private static final String LINE_SEPARATOR = "\n";

        /**
         * One level of indentation. An entry carries one, a detail carries two.
         */
        private static final String INDENT = "  ";

        /**
         * Any Unicode line-break sequence: {@code \n}, {@code \r}, {@code \r\n} and the handful of
         * rarer separators {@link String#lines()} also splits on. A part carrying one of these would
         * put whatever follows it at column zero - headline level, in a layout that has exactly one
         * headline - or, at the end of a part, would make {@link #render()} end with a separator,
         * contradicting its own {@code @return}.
         */
        private static final Pattern LINE_TERMINATOR = Pattern.compile("\\R");

        /**
         * The text so far, headline first, with no separator after the last line.
         */
        private final StringBuilder text;

        /**
         * Whether an entry has been added, which is what a detail is allowed to belong to. A detail
         * before the first entry would be indented under the headline, which is a level this layout
         * does not have.
         */
        private boolean hasEntry;

        /**
         * Starts a description with its headline.
         *
         * @param headline the first line, saying what the described thing is
         */
        private Description(final @NotNull String headline) {
            this.text = new StringBuilder(headline);
        }

        /**
         * Starts a description with the line that says what the described thing is.
         *
         * <p>A type whose {@code toString} already renders a summary passes that summary here,
         * rather than writing a second spelling of it.
         *
         * @param headline the first line, which is not indented
         * @return a description carrying that headline and nothing else yet
         * @throws NullPointerException     if the headline is {@code null}
         * @throws IllegalArgumentException if the headline is blank, because a description whose
         *                                  first line says nothing names nothing, or if it carries a
         *                                  line terminator, because a headline is exactly one line
         */
        public static @NotNull Description of(final @NotNull String headline) {
            Objects.requireNonNull(headline, "headline");
            if (isBlank(headline)) {
                throw new IllegalArgumentException(
                        "A description's headline says what is being described and must not be blank.");
            }
            requireNoLineTerminator(headline, "A description's headline");
            return new Description(headline);
        }

        /**
         * Adds one part of the described thing, on its own line, indented two spaces.
         *
         * @param entry the line, such as the name of a list about to be spelled out
         * @return this description, so that entries and details read in the order they render in
         * @throws NullPointerException     if the entry is {@code null}
         * @throws IllegalArgumentException if the entry is blank, or if it carries a line
         *                                  terminator, because an entry is exactly one line and a
         *                                  second one would render at headline level
         */
        public @NotNull Description entry(final @NotNull String entry) {
            Objects.requireNonNull(entry, "entry");
            if (isBlank(entry)) {
                throw new IllegalArgumentException("A description entry must not be blank.");
            }
            requireNoLineTerminator(entry, "A description entry");
            this.text.append(LINE_SEPARATOR).append(INDENT).append(entry);
            this.hasEntry = true;
            return this;
        }

        /**
         * Adds one line belonging to the entry above it, indented four spaces.
         *
         * @param detail the line, such as one element of the list the entry named
         * @return this description, so that entries and details read in the order they render in
         * @throws NullPointerException     if the detail is {@code null}
         * @throws IllegalArgumentException if the detail is blank, or if it carries a line
         *                                  terminator, because a detail is exactly one line and a
         *                                  second one would render at headline level
         * @throws IllegalStateException    if no entry has been added yet, because a detail says
         *                                  something about an entry and there is none to say it
         *                                  about
         */
        public @NotNull Description detail(final @NotNull String detail) {
            Objects.requireNonNull(detail, "detail");
            if (isBlank(detail)) {
                throw new IllegalArgumentException("A description detail must not be blank.");
            }
            requireNoLineTerminator(detail, "A description detail");
            if (!this.hasEntry) {
                throw new IllegalStateException(
                        "A detail belongs to the entry above it, and this description has no entry yet. "
                                + "Add the entry it describes first.");
            }
            this.text.append(LINE_SEPARATOR).append(INDENT).append(INDENT).append(detail);
            return this;
        }

        /**
         * Returns whether the given part is empty or made up entirely of characters that print as
         * nothing a reader could point to.
         *
         * <p>{@link String#isBlank()} alone is not enough: it is defined over
         * {@link Character#isWhitespace(int)}, which does not cover every code point that renders as
         * a blank or renders as nothing at all. {@code U+00A0} (no-break space), {@code U+2007}
         * (figure space) and {@code U+202F} (narrow no-break space) pass {@code isWhitespace} as
         * {@code false} yet are invisible padding indistinguishable from an ordinary space, and
         * {@code U+200B} (zero-width space) and {@code U+FEFF} (byte order mark) - Unicode category
         * {@code Cf}, format characters - print as nothing at all. A part made up only of these would
         * pass {@code isBlank()} while naming nothing a reader can see, which is exactly what this
         * check exists to catch; {@link de.splatgames.aether.connex.api.protocol.PhaseId} rejects the
         * same set for a phase name and for the same reason.
         *
         * @param part the part to check
         * @return {@code true} if the part is empty or every code point in it is whitespace, a space
         * character or a format character
         */
        private static boolean isBlank(final @NotNull String part) {
            return part.codePoints().allMatch(codePoint -> Character.isWhitespace(codePoint)
                    || Character.isSpaceChar(codePoint)
                    || Character.getType(codePoint) == Character.FORMAT);
        }

        /**
         * Rejects a part carrying a line terminator.
         *
         * <p>Every part this layout accepts is exactly one line: a part carrying {@code \n} in the
         * middle would put whatever follows it at column zero, which reads as a second headline
         * rather than as this part continuing, and a part ending with one would make {@link #render()}
         * end with a separator, contradicting its own {@code @return}.
         *
         * @param part  the part to check
         * @param label what to call the part in the message, such as {@code "A description entry"}
         * @throws IllegalArgumentException if the part contains a line terminator
         */
        private static void requireNoLineTerminator(final @NotNull String part, final @NotNull String label) {
            if (LINE_TERMINATOR.matcher(part).find()) {
                throw new IllegalArgumentException(
                        label + " must not contain a line separator; this layout gives every part "
                                + "exactly one line of its own.");
            }
        }

        /**
         * Returns the description as one string.
         *
         * <p>Reading it changes nothing: a description may be rendered, added to and rendered
         * again, and the second answer is the first with the additions.
         *
         * @return the headline and every entry and detail added since, separated by {@code \n},
         * with no separator after the last line
         */
        public @NotNull String render() {
            return this.text.toString();
        }
    }
}
