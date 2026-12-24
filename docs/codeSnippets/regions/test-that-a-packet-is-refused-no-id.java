@Test
void aReadingHasNoIdBeforeTheLogin() {
    connectStation();

    assertThrows(IllegalArgumentException.class,
            () -> initiatorSide().send(new Reading(1, -125)));
    assertEquals(List.of(), this.stored);
}
