@Test
void hostileBytesAreRefused() {
    // "roof", then 2,097,151 readings announced and none sent
    assertThat(refusal("04726f6f66 ffff7f"))
            .isEqualTo(Diagnostics.ELEMENT_COUNT_EXCEEDS_LIMIT);
    // three readings announced, one sent
    assertThat(refusal("04726f6f66 03 f901"))
            .isEqualTo(Diagnostics.BUFFER_UNDERRUN);
    // a name of 33 bytes announced
    assertThat(refusal("21726f6f66"))
            .isEqualTo(Diagnostics.LENGTH_EXCEEDS_LIMIT);
    // one reading of 70.1 degrees
    assertThat(refusal("04726f6f66 01 fa0a"))
            .isEqualTo(HourlyReadings.IMPOSSIBLE_TEMPERATURE);
}

private static DiagnosticCode refusal(String hex) {
    byte[] bytes = HexFormat.of().parseHex(hex.replace(" ", ""));
    PacketBuffer in = PacketBuffer.wrapping(Unpooled.wrappedBuffer(bytes));
    try {
        HourlyReadings.CODEC.decode(in);
        return null;
    } catch (ProtocolViolationException refused) {
        return refused.code();
    }
}
