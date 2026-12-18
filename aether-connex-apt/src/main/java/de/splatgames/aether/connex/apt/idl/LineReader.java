package de.splatgames.aether.connex.apt.idl;

import org.jetbrains.annotations.NotNull;

import java.io.IOException;
import java.io.Reader;

/**
 * Reads a schema file one line at a time, refusing a line before it is accumulated rather than
 * after.
 *
 * <p>A schema read from a dependency is input somebody else wrote, so the length of one line is
 * bounded and the bound is enforced while the line is being built: the character that would take a
 * line past the maximum is never appended, and a file that is one enormous line costs the maximum
 * and not the file.
 *
 * <h2>Thread safety</h2>
 *
 * <p>None. One reader belongs to one parse, and a parse runs on one thread.
 *
 * @author Erik Pförtner
 * @see Parser
 * @since 0.1.0
 */
final class LineReader {

    /**
     * The decoded characters of the file, read one at a time.
     */
    private final Reader source;

    /**
     * The longest line this parse accepts, measured in characters of the line itself.
     */
    private final int maxLineCharacters;

    /**
     * The line being built, reused across lines so that a file costs one buffer rather than one per
     * line.
     */
    private final StringBuilder accumulated = new StringBuilder();

    /**
     * The line the last {@link #next()} completed, empty before the first one.
     */
    private String line = "";

    /**
     * Creates a reader over one source.
     *
     * @param source            the characters of the file, already decoded
     * @param maxLineCharacters the longest line this parse accepts, checked by the caller before it
     *                          gets here
     */
    LineReader(final @NotNull Reader source, final int maxLineCharacters) {
        this.source = source;
        this.maxLineCharacters = maxLineCharacters;
    }

    /**
     * What one call to {@link #next()} found.
     */
    enum Reading {

        /**
         * A line was read and is available from {@link #line()}.
         */
        LINE,

        /**
         * The source is exhausted; there is no line.
         */
        END,

        /**
         * A line reached the maximum length before it ended, and nothing more of the file is read.
         */
        OVER_LENGTH
    }

    /**
     * Reads the next line.
     *
     * <p>A carriage return is held back rather than appended, because the half of a {@code CR LF}
     * terminator that arrives first is not a character of the line and must not be measured as one:
     * a line of exactly the maximum reads under {@code LF} and would be refused under {@code CR LF},
     * at a column no character occupies, in a format whose own documentation promises that a
     * checkout which rewrote line endings still reads. A carriage return followed by anything else
     * is an ordinary character of the line and is appended then, one position late.
     *
     * @return what was found; the line itself is read back with {@link #line()}
     * @throws IOException if the source could not be read
     */
    @NotNull Reading next() throws IOException {
        this.accumulated.setLength(0);
        int character = this.source.read();
        if (character < 0) {
            return Reading.END;
        }
        boolean held = false;
        while (character >= 0 && character != '\n') {
            if (held && !appendCharacter('\r')) {
                return Reading.OVER_LENGTH;
            }
            held = character == '\r';
            if (!held && !appendCharacter((char) character)) {
                return Reading.OVER_LENGTH;
            }
            character = this.source.read();
        }
        this.line = this.accumulated.toString();
        return Reading.LINE;
    }

    /**
     * Returns the line the last {@link #next()} read.
     *
     * @return the line, without its terminator, and the empty string before the first read
     */
    @NotNull String line() {
        return this.line;
    }

    /**
     * Appends one character unless the line is already at its maximum.
     *
     * @return whether the character fitted
     */
    private boolean appendCharacter(final char value) {
        if (this.accumulated.length() == this.maxLineCharacters) {
            return false;
        }
        this.accumulated.append(value);
        return true;
    }
}
