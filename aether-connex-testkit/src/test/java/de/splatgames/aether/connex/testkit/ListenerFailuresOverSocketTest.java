package de.splatgames.aether.connex.testkit;

class ListenerFailuresOverSocketTest extends SocketProtocolTest implements ListenerFailureConversation {

    @Override
    public void closeTier() {
        closeTheTier();
    }
}
