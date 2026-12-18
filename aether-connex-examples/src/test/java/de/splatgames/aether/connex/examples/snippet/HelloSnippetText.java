package de.splatgames.aether.connex.examples.snippet;

import java.io.IOException;
import java.net.URISyntaxException;
import java.util.List;

/**
 * Reads the one snippet on {@code HelloExample}, which is what the README's five-minute start is
 * taken from.
 */
final class HelloSnippetText {

    private HelloSnippetText() {
    }

    static String body() throws URISyntaxException, IOException {
        final var file = ExampleSources.mainSources().resolve("hello/HelloExample.java");
        final List<SnippetExtractor.Snippet> snippets =
                SnippetExtractor.snippetsIn(file, ExampleSources.read(file));
        if (snippets.isEmpty()) {
            throw new IllegalStateException("HelloExample carries no snippet, so the README's start "
                    + "has nothing to be compared against.");
        }
        return snippets.get(snippets.size() - 1).body();
    }
}
