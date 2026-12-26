package de.splatgames.aether.connex.testkit;

class ListenerFailuresOverLocalTest extends LocalProtocolTest implements ListenerFailureConversation {

    @Override
    public void closeTier() {
        closeTheTier();
    }
}
