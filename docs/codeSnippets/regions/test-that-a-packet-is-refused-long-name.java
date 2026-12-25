@Test
void aNameThatIsTooLongNeverReachesTheListener() {
    connectStation();

    initiatorSide().send(new Login("x".repeat(65), "secret"));

    awaitUntil(this.closed::isDone);
    assertEquals(List.of(), this.logins);
}
