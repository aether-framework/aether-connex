@Test
void aReadingBeforeTheLoginClosesTheConnection() {
    connectStation();

    initiatorSide().enterPhase(StationProtocol.REPORTING);
    initiatorSide().send(new Reading(1, -125));

    awaitUntil(this.closed::isDone);
    assertEquals(List.of(), this.stored);
}
