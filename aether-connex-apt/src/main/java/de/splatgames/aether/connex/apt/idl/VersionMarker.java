package de.splatgames.aether.connex.apt.idl;

import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Recognizing the line that says which schema format a file is written in.
 *
 * <p>A schema file's first line is its version marker and no other line may be one. Two different
 * questions follow from that, and they are here together because both are about the same line seen
 * from different places in a parse: whether a first line that is not a marker this release reads is
 * nevertheless a marker of this format, and whether a line further down is a second marker.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No instances and no state.
 *
 * @author Erik Pförtner
 * @see Grammar.Version
 * @since 0.1.0
 */
final class VersionMarker {

    /**
     * Never instantiated: every answer here is a function of its arguments.
     */
    private VersionMarker() {
    }

    /**
     * Returns whether a first line names a version of this format, whether or not this release can
     * read it.
     *
     * <p>What this separates is a file written for a later release from a file that is not a schema
     * at all, because the two get different advice: the first says to build against a release that
     * reads the version, and the second says what a marker line looks like.
     *
     * <p>The model's own predicate answers whether a line begins with this format's marker prefix,
     * which {@code "connex schema 1 "} with one trailing space does as readily as a real marker.
     * Routing that line to the wrong refusal would tell the developer to build against a release
     * that reads their version, and the version they wrote is the one in their hands. So the prefix
     * has to be followed by a separator and exactly one version token before a line is taken for
     * this format's.
     *
     * @param line the file's first line
     * @return whether it names a version of this format
     * @throws NullPointerException if the line is {@code null}
     */
    static boolean namesAVersionOfThisFormat(final @NotNull String line) {
        if (!Grammar.Version.isMarkerLine(line)) {
            return false;
        }
        final String prefix = prefix();
        if (!line.startsWith(prefix)) {
            return false;
        }
        final String version = line.substring(prefix.length());
        if (version.isEmpty()) {
            return false;
        }
        for (int index = 0; index < version.length(); index++) {
            if (Word.isSeparator(version.charAt(index))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns whether a body line is a second version marker.
     *
     * <p>A body line is measured by its words rather than by its text, because indentation is
     * nothing in this language and a marker indented by a merge is still the mistake. The last word
     * is the version itself and is not compared, so a marker for any version is recognized as a
     * second marker rather than only a marker for this one.
     *
     * @param words the line's words
     * @return whether the line is a version marker
     * @throws NullPointerException if the words are {@code null}
     */
    static boolean isAVersionMarkerLine(final @NotNull List<Word> words) {
        final List<Word> marker = Word.split(Grammar.Version.V1.marker());
        if (words.size() != marker.size()) {
            return false;
        }
        for (int index = 0; index < marker.size() - 1; index++) {
            if (!words.get(index).text().equals(marker.get(index).text())) {
                return false;
            }
        }
        return true;
    }

    /**
     * Returns everything of a marker line up to and including the separator before the version.
     */
    private static @NotNull String prefix() {
        final String known = Grammar.Version.V1.marker();
        return known.substring(0, known.lastIndexOf(' ') + 1);
    }
}
