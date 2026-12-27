package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.testkit.LocalProtocolTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import static org.junit.jupiter.api.Assertions.assertTrue;

// @start region="test-over-a-real-connection-pieces"
class StationInPiecesTest extends LocalProtocolTest
        implements StationConversation {

    @BeforeEach
    void sendOneByteAtATime() {
        fragmentEveryWriteInto(1);
    }

    @AfterEach
    void theCollectorReceivedMoreThanTwoPieces() {
        assertTrue(deliveriesToTheAcceptor() > 2);
    }
}
// @end
