package de.splatgames.aether.connex.testkit;

class ListenerFailuresOverEmbeddedTest extends EmbeddedProtocolTest implements ListenerFailureConversation {

    @Override
    public void closeTier() {
        closeTheTier();
    }
}
