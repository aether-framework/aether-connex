package de.splatgames.aether.connex.apt.idl;

import org.jetbrains.annotations.NotNull;

/**
 * How text out of a schema file is quoted back into a diagnostic.
 *
 * <p>Every refusal this parser makes quotes the word that caused it, because a developer finds the
 * mistake by recognizing their own text. Two things stop that from being a plain concatenation, and
 * both are here: a crafted file must not be able to make one diagnostic carry a line of itself, and
 * a word containing a character that renders as blank produces a sentence about a word nobody can
 * see the shape of.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No instances and no state.
 *
 * @author Erik Pförtner
 * @see Parser.Problem
 * @since 0.1.0
 */
final class QuotedText {

    /**
     * The longest run of the file's own text one diagnostic quotes back.
     *
     * <p>A description names the text that produced the mistake, and that text comes out of the
     * file; without a cap, one problem retains as much of a line as the line maximum allows. A
     * developer identifies a word by its first characters, so this is what a diagnostic needs and
     * the rest is what an attacker would have supplied.
     */
    private static final int LONGEST_QUOTED_TEXT = 48;

    /**
     * What marks text that was cut, so a reader can tell a shortened quotation from a short word.
     */
    private static final String ELLIPSIS = "...";

    /**
     * Never instantiated: every answer here is a function of its arguments.
     */
    private QuotedText() {
    }

    /**
     * Quotes text out of the file, cut so that one diagnostic stays readable.
     *
     * <p>Cut rather than refused: the point of quoting is that a developer recognizes the word, and
     * the first characters of it are what does that. A file whose words are each a kilobyte long
     * still reports one mistake per line and each report stays the size of a sentence.
     *
     * @param text the text as the file spelled it
     * @return the same text, or its first characters followed by an ellipsis
     * @throws NullPointerException if the text is {@code null}
     */
    static @NotNull String quoted(final @NotNull String text) {
        return text.length() <= LONGEST_QUOTED_TEXT
                ? text
                : text.substring(0, LONGEST_QUOTED_TEXT) + ELLIPSIS;
    }

    /**
     * Returns a sentence naming the first character of a word that does not render as itself, or the
     * empty string when every character does.
     *
     * <p>A word joined by a character that renders as a space, or by one that renders as nothing at
     * all, produces a sentence about a word the developer cannot see the shape of: the line reads
     * {@code text m 16} and the diagnostic quotes {@code text m}. The word is known and so is where
     * the character sits, so both are said rather than left to be guessed at.
     *
     * @param word the word a refusal is about
     * @return a sentence to append to that refusal, beginning with a space, or the empty string
     * @throws NullPointerException if the word is {@code null}
     */
    static @NotNull String unreadableCharacterNote(final @NotNull Word word) {
        final String text = word.text();
        for (int index = 0; index < text.length(); index++) {
            final char value = text.charAt(index);
            if (!rendersAsItself(value)) {
                return " One character of it is invisible or renders as something else: "
                        + named(value) + ", at column " + (word.column() + index) + ".";
            }
        }
        return "";
    }

    /**
     * Returns whether a character shows a reader what it is.
     *
     * <p>Whitespace of every kind is excluded rather than only the two separators this language has:
     * a non-breaking space is not a separator here, which is exactly why a word containing one looks
     * like two words and needs saying.
     */
    private static boolean rendersAsItself(final char value) {
        final int type = Character.getType(value);
        return !Character.isWhitespace(value) && !Character.isSpaceChar(value)
                && type != Character.CONTROL && type != Character.FORMAT
                && type != Character.SURROGATE && type != Character.UNASSIGNED
                && type != Character.PRIVATE_USE;
    }

    /**
     * Names a character by its code point, and by its Unicode name where it has one.
     *
     * <p>The code point comes first because it is what a developer searches for, and it is always
     * available; the name is added when the platform knows one, because it is what makes the code
     * point mean something on sight.
     */
    private static @NotNull String named(final char value) {
        final String point = String.format("U+%04X", (int) value);
        final String name = Character.getName(value);
        return name == null ? point : point + " " + name;
    }
}
