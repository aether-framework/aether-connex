package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.testkit.SocketProtocolTest;

// @start region="test-over-a-real-connection-socket"
class StationSocketTest extends SocketProtocolTest
        implements StationConversation {

    @Override
    protected long awaitBoundSeconds() {
        return 5;
    }
}
// @end
