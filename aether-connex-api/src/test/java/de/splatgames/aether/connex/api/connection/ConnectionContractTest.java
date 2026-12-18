package de.splatgames.aether.connex.api.connection;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

// Ordering and close-idempotency are properties of an implementation, and this module cannot reach
// an event loop even in test scope: netty-transport is refused by the api pom's banned-dependency
// rule, which carries no scope qualifier. So what is checked here is that the promises a caller
// will build on are actually written down on the interface; the tests of aether-connex-core prove
// that the implementation keeps them.
//
// Every assertion below is read from the specific doc comment that carries the promise - the
// class-level comment's own named section, or a single method's own comment - rather than from
// every javadoc block in the file concatenated together. A promise sitting in the wrong comment,
// or a second sentence contradicting it from somewhere else in the file, is what a concatenated
// read cannot tell apart from the real thing; reading each promise from its own place can.
class ConnectionContractTest {

    private static final Path SOURCE = Path.of(
            "src/main/java/de/splatgames/aether/connex/api/connection/Connection.java");

    private static final Pattern MARKUP = Pattern.compile("\\{@(?:code|link)\\s+#?([^}]*?)}");
    private static final Pattern SECTION_HEADER = Pattern.compile("<h2>(.*?)</h2>");

    private static String source;
    private static String classDocumentation;
    private static Map<String, String> classDocumentationSections;
    private static String sendDocumentation;
    private static String closeDocumentation;
    private static String onCloseDocumentation;
    private static String closeListenerDocumentation;

    @BeforeAll
    static void readTheDocumentation() throws IOException {
        assertThat(Files.isRegularFile(SOURCE))
                .as("the published source must be readable from the module directory: "
                        + SOURCE.toAbsolutePath())
                .isTrue();
        source = Files.readString(SOURCE, StandardCharsets.UTF_8);

        classDocumentation = normalize(javadocBefore(source, "public interface Connection {"));
        assertThat(classDocumentation)
                .as("the interface's own doc comment must have been extracted, or every assertion "
                        + "below passes against an empty string")
                .hasSizeGreaterThan(1000);
        classDocumentationSections = sectionsOf(classDocumentation);
        assertThat(classDocumentationSections)
                .as("the class comment must carry its named sections, or a promise moved out of "
                        + "one would go unnoticed")
                .containsKeys("Ordering", "Closing", "The phase a connection is in");

        sendDocumentation = normalize(javadocBefore(source, "void send(@NotNull Packet<?> packet);"));
        closeDocumentation = normalize(javadocBefore(source, "void close();"));
        onCloseDocumentation = normalize(
                javadocBefore(source, "void onClose(@NotNull CloseListener listener);"));
        closeListenerDocumentation = normalize(javadocBefore(source, "interface CloseListener {"));
    }

    @Test
    void theOrderingOfSendsIsPromisedAcrossThreadsRatherThanLeftToACallerToArrange() {
        final String ordering = section("Ordering");

        assertThat(ordering)
                .as("a caller must be told that a send from another thread cannot overtake one the "
                        + "event loop made earlier")
                .contains("a send made from outside the connection's event loop is ordered with "
                        + "respect to sends made from inside it");
        assertThat(ordering)
                .as("and told that arranging it by hand adds nothing, or half of them will")
                .contains("A caller does not have to synchronize its own sends");
        assertThat(ordering)
                .as("the ordering section must not itself carry the weaker, contradicting promise "
                        + "that one thread's sends may overtake another's")
                .doesNotContainIgnoringCase("may overtake sends");
    }

    @Test
    void theOrderingPromiseIsStatedAsAnObligationOnEveryImplementation() {
        assertThat(section("Ordering"))
                .as("an implementation reading this interface must find the ordering written as "
                        + "something it owes rather than something it may assume")
                .contains("This is an obligation every implementation of this interface carries");
    }

    @Test
    void closingTwiceIsPromisedToBeHarmlessFromAnyThread() {
        final String closing = section("Closing");

        assertThat(closing)
                .contains("may be called any number of times, from any thread")
                .contains("every later call does nothing, is not an error and returns normally");
        assertThat(closing)
                .as("the closing section must not carry the contradicting shape that a second "
                        + "close may be rejected as an error")
                .doesNotContainIgnoringCase("may reject a second close")
                .doesNotContain("IllegalStateException");
    }

    @Test
    void theCloseListenersArePromisedToRunExactlyOnceHoweverManyTimesCloseIsCalled() {
        assertThat(section("Closing"))
                .as("running the close callbacks twice is the failure this sentence rules out")
                .contains("runs exactly once, no matter how many calls to close there were");
    }

    @Test
    void aPacketAlreadySentIsPromisedToBeWrittenBeforeTheConnectionClosesButNotWaitedOnForever() {
        final String closing = section("Closing");

        assertThat(closing)
                .as("send-then-close is the shape every disconnect message is written in")
                .contains("written to the connection before it is closed");
        assertThat(closing)
                .as("the wait for that write has to be bounded, or a peer that stops reading holds "
                        + "the connection and its outbound buffer open forever")
                .contains("does not wait for that write to leave indefinitely")
                .contains("closes the connection once that bound elapses");
    }

    @Test
    void aSendAfterTheConnectionHasClosedIsPromisedNotToThrow() {
        assertThat(section("Closing"))
                .as("closing can be caused by the peer, so a caller cannot avoid that race by "
                        + "checking first")
                .contains("A send made after the connection has closed is discarded and does not throw");
    }

    @Test
    void anUnregisteredPacketIsAnIllegalArgumentRatherThanAProtocolDefinitionException() {
        assertThat(sendDocumentation)
                .as("send()'s own comment, not the class comment, is where a caller reads what an "
                        + "unregistered packet does")
                .contains("is reported as an IllegalArgumentException");
        assertThat(source)
                .as("the throws block on send() must list the exception its own text promises")
                .contains("@throws IllegalArgumentException");
    }

    @Test
    void anUnregisteredPacketSentOffTheEventLoopClosesRatherThanBeingSilentlySwallowed() {
        assertThat(sendDocumentation)
                .as("send()'s comment must name what happens off the event loop, not merely what "
                        + "does not happen")
                .contains("closes the connection instead of throwing")
                .contains("reported rather than silently swallowed");
    }

    @Test
    void aSendAfterCloseDiscardsRatherThanReportingAnUnregisteredPacket() {
        assertThat(sendDocumentation)
                .as("close(); send(unregisteredPacket); must resolve to one rule rather than "
                        + "leaving both to race")
                .contains("that discard rule is checked first");
    }

    @Test
    void onCloseOrderingIsPromisedOnlyAmongListenersRunningOnTheEventLoop() {
        assertThat(onCloseDocumentation)
                .as("the ordering promise must be scoped to listeners the event loop actually runs, "
                        + "not to every listener regardless of when it was registered")
                .contains("Ordering is promised only among listeners that were registered while the "
                        + "connection was still open")
                .contains("outside that ordering entirely");
    }

    @Test
    void onCloseIsForRegistrationMadeOnceAtSetupRatherThanPerPacket() {
        assertThat(onCloseDocumentation)
                .as("the no-removal justification is about lifetime, and this sentence is the "
                        + "separate one about count that a per-packet registration would violate")
                .contains("not from inside a per-packet callback");
    }

    @Test
    void everyPromiseAboveIsMadeOnTheInterfaceRatherThanOnSomeImplementation() {
        assertThat(Connection.class.isInterface())
                .as("the contract is stated where every implementation inherits it")
                .isTrue();

        final long abstractMethods = Arrays.stream(Connection.class.getMethods())
                .filter(method -> Modifier.isAbstract(method.getModifiers()))
                .count();
        assertThat(abstractMethods)
                .as("an empty interface would also pass isInterface(); the promises above are "
                        + "carried by real abstract methods, not by the declaration alone")
                .isGreaterThanOrEqualTo(6);
    }

    @Test
    void noContradictingShapeIsAnywhereInTheClassCommentEvenOutsideANamedSection() {
        // A sentence appended after the last <h2> section - after "Thread safety", ahead of the
        // trailing @since tag - lands outside every section this test reads by name, so a
        // per-section "does not contain" check alone would miss it. This check reads the whole
        // class comment instead, which is what actually catches the two adversarial sentences the
        // reviewer demonstrated: a rejected second close, and a send that may overtake another.
        assertThat(classDocumentation)
                .as("nothing anywhere in the class comment may say a second close can be rejected")
                .doesNotContainIgnoringCase("may reject a second close")
                .doesNotContain("IllegalStateException")
                .as("nor that a send from one thread may overtake a send from another")
                .doesNotContainIgnoringCase("may overtake sends")
                .doesNotContainIgnoringCase("may overtake another");
    }

    @Test
    void movingTheOrderingSectionIntoCloseListenersOwnCommentIsNotWhatThisTestAccepts() {
        assertThat(closeListenerDocumentation)
                .as("CloseListener.onClose's own comment describes what the callback receives, not "
                        + "the ordering of sends; the ordering promise has its own section on the "
                        + "class comment and this test reads it from there specifically")
                .doesNotContain("a send made from outside the connection's event loop is ordered");
    }

    private static String section(final String title) {
        final String text = classDocumentationSections.get(title);
        assertThat(text)
                .as("no \"" + title + "\" section was found on Connection's own class comment")
                .isNotNull();
        return text;
    }

    private static String javadocBefore(final String source, final String anchor) {
        final int anchorIndex = source.indexOf(anchor);
        assertThat(anchorIndex)
                .as("anchor not found in Connection.java: " + anchor)
                .isNotNegative();
        final String before = source.substring(0, anchorIndex);
        final int commentEnd = before.lastIndexOf("*/");
        assertThat(commentEnd)
                .as("no doc comment closes before anchor: " + anchor)
                .isNotNegative();
        final int commentStart = before.lastIndexOf("/**", commentEnd);
        assertThat(commentStart)
                .as("no doc comment opens before anchor: " + anchor)
                .isNotNegative();
        return source.substring(commentStart, commentEnd + 2);
    }

    private static Map<String, String> sectionsOf(final String normalizedClassDocumentation) {
        final Map<String, String> sections = new LinkedHashMap<>();
        final Matcher headers = SECTION_HEADER.matcher(normalizedClassDocumentation);
        final List<String> titles = new ArrayList<>();
        final List<Integer> contentStarts = new ArrayList<>();
        final List<Integer> headerStarts = new ArrayList<>();
        while (headers.find()) {
            titles.add(headers.group(1));
            headerStarts.add(headers.start());
            contentStarts.add(headers.end());
        }
        for (int i = 0; i < titles.size(); i++) {
            final int begin = contentStarts.get(i);
            final int end = (i + 1 < titles.size()) ? headerStarts.get(i + 1)
                    : normalizedClassDocumentation.length();
            sections.put(titles.get(i), normalizedClassDocumentation.substring(begin, end));
        }
        return sections;
    }

    /**
     * Squashes a raw {@code /** ... *&#47;} block into one line the way a leading-asterisk comment
     * reads, then strips {@code {@code X}} and {@code {@link ...#X}} down to the bare identifier
     * they name, so a promise pinned as {@code {@code close}} keeps matching once it is spelled
     * {@code {@link #close()}} instead - the shape of the tag is not the contract, the words are.
     */
    private static String normalize(final String rawBlock) {
        final String squashed = rawBlock.replaceAll("\\s*\\n\\s*\\*\\s?", " ");
        final Matcher matcher = MARKUP.matcher(squashed);
        final StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String inner = matcher.group(1);
            if (inner.endsWith("()")) {
                inner = inner.substring(0, inner.length() - 2);
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(inner));
        }
        matcher.appendTail(result);
        return result.toString();
    }
}
