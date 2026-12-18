package de.splatgames.aether.connex.testkit;

import de.splatgames.aether.connex.testkit.GreetingConversation.Heard;
import de.splatgames.aether.connex.testkit.GreetingConversation.Hello;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;

import static org.assertj.core.api.Assertions.assertThat;

// @TestInstance(PER_CLASS) is an ordinary JUnit configuration a user of this published harness may
// pick - one instance, and therefore one LocalProtocolTest, serving every @Test method below in the
// order @Order names. What this class proves: closeTheTier() leaves nothing behind for the next
// method to inherit by accident.
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class LocalProtocolPerClassReuseTest extends LocalProtocolTest {

    @Test
    @Order(1)
    void firstTestAsksForASplitAndSeesItArriveInPieces() {
        final Heard heard = new Heard();
        fragmentEveryWriteInto(2, 3);
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(deliveriesToTheAcceptor())
                .as("the split this test asked for really did cut the frame into pieces")
                .isGreaterThan(1);
    }

    @Test
    @Order(2)
    void secondTestNeverAskedForASplitAndDoesNotInheritTheFirstTestsPattern() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(deliveriesToTheAcceptor())
                .as("a fragmentEveryWriteInto(2, 3) from an earlier test on the same instance must not "
                        + "still be cutting every write in a test that never asked for it")
                .isEqualTo(1);
    }

    @Test
    @Order(3)
    void thirdTestConnectsAgainRatherThanBeingRefusedAsStillConnected() {
        final Heard heard = new Heard();
        connect(GreetingConversation.protocol(), GreetingConversation.answering(),
                GreetingConversation.listening(heard), GreetingConversation.MAX_FRAME_LENGTH);

        initiatorSide().send(new Hello("ada"));

        awaitUntil(() -> !heard.names().isEmpty());
        assertThat(heard.names()).containsExactly("ada");
    }
}
