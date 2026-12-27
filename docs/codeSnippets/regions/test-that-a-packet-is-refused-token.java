@Test
void aWrongTokenClosesTheConnection() {
    connectStation();

    initiatorSide().send(new Login("north-pier", "guessed"));

    awaitUntil(this.closed::isDone);
    assertEquals(1, this.logins.size());
    assertFalse(this.ready.isDone());
}
