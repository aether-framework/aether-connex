package de.splatgames.aether.connex.apt.idl;

import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

/**
 * One word of a schema line, and the column it starts at.
 *
 * <p>This language is line oriented and, within a line, word oriented: every declaration is a
 * keyword followed by a fixed number of words, and every refusal points at one of them. Carrying the
 * column with the text is what lets a diagnostic name the position of the word that caused it rather
 * than the position of the line it sat in.
 *
 * <h2>Why splitting lives here</h2>
 *
 * <p>Because what a word is and where it starts are one decision. A splitter that returned plain
 * strings would leave every caller to re-derive the column by searching the line for the text, which
 * is wrong the moment one word appears twice.
 *
 * <p>Columns are one-based, matching what {@link Parser.Position} publishes and what an editor
 * shows.
 *
 * @param text   the word itself, never empty and never containing a separator
 * @param column the one-based column the word starts at
 * @author Erik Pförtner
 * @since 0.1.0
 */
record Word(@NotNull String text, int column) {

    /**
     * Splits a line into its words.
     *
     * <p>Runs of separators collapse and leading ones are skipped, so indentation costs nothing:
     * this language gives whitespace no meaning beyond separating words, and a schema indented for
     * readability parses as the same schema.
     *
     * @param text the line, without its terminator
     * @return its words in order, empty for a blank line
     * @throws NullPointerException if the text is {@code null}
     */
    static @NotNull List<Word> split(final @NotNull String text) {
        final List<Word> words = new ArrayList<>();
        int index = 0;
        while (index < text.length()) {
            while (index < text.length() && isSeparator(text.charAt(index))) {
                index++;
            }
            if (index >= text.length()) {
                break;
            }
            final int start = index;
            while (index < text.length() && !isSeparator(text.charAt(index))) {
                index++;
            }
            words.add(new Word(text.substring(start, index), start + 1));
        }
        return words;
    }

    /**
     * Returns whether a character separates two words.
     *
     * <p>A space and a tab, and nothing else. Every other character that renders as blank - a
     * non-breaking space, a zero-width joiner - stays part of the word it sits in, so a word that
     * looks like two is refused as the one word it is, with a note saying which character made it
     * look that way.
     *
     * @param character the character to ask about
     * @return whether it separates words
     */
    static boolean isSeparator(final char character) {
        return character == ' ' || character == '\t';
    }
}
