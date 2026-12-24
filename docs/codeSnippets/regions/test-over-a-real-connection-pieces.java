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
