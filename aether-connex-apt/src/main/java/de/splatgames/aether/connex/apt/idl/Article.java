package de.splatgames.aether.connex.apt.idl;

import org.jetbrains.annotations.NotNull;

/**
 * Puts the right indefinite article in front of a noun phrase a refusal names.
 *
 * <p>Both reporters in this package build refusals from a template and a noun phrase - "a component
 * name", "a packet package", "an enum type" - and the article is part of the sentence rather than
 * part of the phrase. Concatenating a fixed {@code "A "} produces "A enum type", which is what this
 * exists to stop: a published sentence with a grammatical mistake in it reads as carelessness about
 * everything else the sentence says.
 *
 * <h2>The rule this uses, and the rule English actually has</h2>
 *
 * <p>This looks at the first letter and answers {@code An} for a vowel. That is not the English rule,
 * which is about the sound: "an hour" begins with a vowel sound and a consonant, "a unicorn" the
 * other way round. It is right for every phrase this package passes it, and it is wrong for the first
 * phrase somebody adds that begins with a silent {@code h} or a {@code eu}. A new noun phrase is
 * checked by reading the sentence it produces, and the golden text of this module's refusals is where
 * that reading is recorded.
 *
 * <h2>Thread safety</h2>
 *
 * <p>No instances and no state.
 *
 * @author Erik Pförtner
 * @since 0.1.0
 */
final class Article {

    private static final String VOWELS = "aeiouAEIOU";

    /**
     * Never instantiated: the answer is a function of its argument.
     */
    private Article() {
    }

    /**
     * Returns the noun phrase with its indefinite article in front of it, capitalised to open a
     * sentence.
     *
     * @param noun the noun phrase, as the caller names it in the refusal
     * @return {@code "An "} or {@code "A "} followed by the phrase
     * @throws NullPointerException if the noun is {@code null}
     */
    static @NotNull String of(final @NotNull String noun) {
        if (noun.isEmpty()) {
            return "A " + noun;
        }
        return (VOWELS.indexOf(noun.charAt(0)) >= 0 ? "An " : "A ") + noun;
    }
}
