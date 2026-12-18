package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.testkit.GreetingConversation.Heard;
import de.splatgames.aether.connex.testkit.GreetingConversation.Hello;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;

import static org.assertj.core.api.Assertions.assertThat;

// One instance serving both @Test methods below, in order - the same configuration
// LocalProtocolPerClassReuseTest exercises, here for the tier whose closeTheTier() has to clear a
// channel and a connection rather than a delivery count.
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class EmbeddedProtocolPerClassReuseTest extends EmbeddedProtocolTest {

    @Test
    @Order(1)
    void firstTestConnectsAndTalks() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(heard.names()).containsExactly("ada");
    }

    @Test
    @Order(2)
    void secondTestConnectsAgainRatherThanBeingRefusedAsStillConnected() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("beatrix"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(heard.names())
                .as("a channel and a connection from a test method that already closed must not still "
                        + "be the ones this method's send() travels over")
                .containsExactly("beatrix");
    }
}
