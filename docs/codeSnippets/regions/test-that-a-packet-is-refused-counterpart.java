@Test
void theSameReadingAfterTheLoginIsStored() {
    connectStation();

    initiatorSide().send(new Login("north-pier", "secret"));
    awaitUntil(this.ready::isDone);
    initiatorSide().send(new Reading(1, -125));

    awaitUntil(() -> this.stored.size() == 1);
    assertFalse(this.closed.isDone());
}
