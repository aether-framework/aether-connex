package de.splatgames.aether.connex.testkit;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

// Names all three GreetingsOver*Test classes by their class literal. Deleting any one of them - the
// same regression "the same protocol test runs unchanged at all three tiers" is meant to catch -
// breaks this file's compilation, so the build fails rather than staying green with the claim quietly
// reduced to two tiers.
class AllThreeTiersRunTheSharedProtocolTestTest {

    @Test
    void theEmbeddedSubclassExtendsTheEmbeddedTierAndImplementsTheSharedConversation() {
        assertThat(EmbeddedProtocolTest.class).isAssignableFrom(GreetingsOverAnEmbeddedChannelTest.class);
        assertThat(GreetingConversation.class).isAssignableFrom(GreetingsOverAnEmbeddedChannelTest.class);
    }

    @Test
    void theLocalSubclassExtendsTheLocalTierAndImplementsTheSharedConversation() {
        assertThat(LocalProtocolTest.class).isAssignableFrom(GreetingsOverALocalChannelTest.class);
        assertThat(GreetingConversation.class).isAssignableFrom(GreetingsOverALocalChannelTest.class);
    }

    @Test
    void theSocketSubclassExtendsTheSocketTierAndImplementsTheSharedConversation() {
        assertThat(SocketProtocolTest.class).isAssignableFrom(GreetingsOverASocketTest.class);
        assertThat(GreetingConversation.class).isAssignableFrom(GreetingsOverASocketTest.class);
    }
}
