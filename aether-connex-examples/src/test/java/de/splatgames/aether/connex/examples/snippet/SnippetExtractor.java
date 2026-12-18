package de.splatgames.aether.connex.examples.snippet;

import org.jetbrains.annotations.NotNull;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Reads the literal text of an inline example out of a source file. The javadoc tool never looks at
// the Java inside a snippet - it copies the text through - so nothing but a scan like this one can
// hand that text to a compiler.
//
// The scan is deliberately over raw text rather than over a doc-comment tree: what has to be
// compiled is the exact characters a reader sees in the source, and any parse that normalizes them
// is checking something the reader is not reading.
final class SnippetExtractor {

    static final String INLINE_OPENING = "{@snippet lang=java :";

    private static final Pattern PUBLIC_TYPE = Pattern.compile(
            "^public\\s+(?:final\\s+|abstract\\s+|sealed\\s+|non-sealed\\s+)*"
                    + "(?:class|interface|record|enum)\\s+(\\w+)",
            Pattern.MULTILINE);

    private SnippetExtractor() {
    }

    record Snippet(@NotNull Path file, @NotNull String typeName, int line, @NotNull String body) {

        @NotNull String where() {
            return this.file.getFileName() + ":" + this.line;
        }

        @NotNull String compilationUnitName() {
            return this.typeName + "Example" + this.line;
        }
    }

    record PublicType(@NotNull Path file, @NotNull String name, int line) {
    }

    static @NotNull List<Snippet> snippetsIn(final @NotNull Path file, final @NotNull String source) {
        final String[] lines = source.split("\n", -1);
        final List<Snippet> snippets = new ArrayList<>();
        for (int index = 0; index < lines.length; index++) {
            if (!strip(lines[index]).equals(INLINE_OPENING)) {
                continue;
            }
            final StringBuilder body = new StringBuilder();
            int depth = 1;
            int cursor = index + 1;
            while (cursor < lines.length) {
                final String content = strip(lines[cursor]);
                depth += braceDelta(content);
                if (depth == 0) {
                    break;
                }
                body.append(content).append('\n');
                cursor++;
            }
            if (depth != 0) {
                throw new IllegalStateException(file + " opens an example on line " + (index + 1)
                        + " that never closes.");
            }
            snippets.add(new Snippet(file, typeNameOf(file), index + 1, body.toString()));
            index = cursor;
        }
        return List.copyOf(snippets);
    }

    static @NotNull List<Integer> snippetOpeningLinesIn(final @NotNull String source) {
        final String[] lines = source.split("\n", -1);
        final List<Integer> openings = new ArrayList<>();
        for (int index = 0; index < lines.length; index++) {
            if (lines[index].contains("{@snippet")) {
                openings.add(index + 1);
            }
        }
        return List.copyOf(openings);
    }

    static @NotNull String lineAt(final @NotNull String source, final int line) {
        return source.split("\n", -1)[line - 1];
    }

    static @NotNull List<PublicType> publicTypesIn(final @NotNull Path file, final @NotNull String source) {
        final Matcher matcher = PUBLIC_TYPE.matcher(source);
        final List<PublicType> types = new ArrayList<>();
        while (matcher.find()) {
            types.add(new PublicType(file, matcher.group(1), lineOf(source, matcher.start())));
        }
        return List.copyOf(types);
    }

    private static @NotNull String typeNameOf(final @NotNull Path file) {
        final String fileName = file.getFileName().toString();
        return fileName.substring(0, fileName.length() - ".java".length());
    }

    private static int lineOf(final @NotNull String source, final int offset) {
        return (int) source.substring(0, offset).chars().filter(character -> character == '\n').count() + 1;
    }

    private static @NotNull String strip(final @NotNull String line) {
        final String leading = line.stripLeading();
        if (!leading.startsWith("*")) {
            return line;
        }
        final String afterStar = leading.substring(1);
        return afterStar.startsWith(" ") ? afterStar.substring(1) : afterStar;
    }

    private static int braceDelta(final @NotNull String content) {
        int delta = 0;
        boolean inString = false;
        boolean inCharacter = false;
        for (int index = 0; index < content.length(); index++) {
            final char character = content.charAt(index);
            if (character == '\\' && (inString || inCharacter)) {
                index++;
            } else if (inString) {
                inString = character != '"';
            } else if (inCharacter) {
                inCharacter = character != '\'';
            } else if (character == '"') {
                inString = true;
            } else if (character == '\'') {
                inCharacter = true;
            } else if (character == '/' && index + 1 < content.length() && content.charAt(index + 1) == '/') {
                return delta;
            } else if (character == '{') {
                delta++;
            } else if (character == '}') {
                delta--;
            }
        }
        return delta;
    }
}
