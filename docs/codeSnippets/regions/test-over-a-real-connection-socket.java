class StationSocketTest extends SocketProtocolTest
        implements StationConversation {

    @Override
    protected long awaitBoundSeconds() {
        return 5;
    }
}
