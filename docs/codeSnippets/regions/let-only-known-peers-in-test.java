@Test
void aStationWithAWrongTokenIsDisconnected() throws Exception {
    assertThat(logIn(new Login("north-pier", "guess"), LONG))
            .isEqualTo("closed");
    assertThat(logIn(new Login("south-pier", "secret"), LONG))
            .isEqualTo("closed");
    assertThat(this.log).isEmpty();
}

@Test
void aSilentStationIsDisconnected() throws Exception {
    assertThat(logIn(null, Duration.ofMillis(200))).isEqualTo("closed");
}
