@Test
void theProtocolBuilds() {
    Protocol protocol = StationProtocol.create();
    assertThat(protocol.initialPhase()).isEqualTo(StationProtocol.LOGIN);
    assertThat(protocol.registrations()).hasSize(4);
}
