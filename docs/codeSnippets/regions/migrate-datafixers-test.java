@Test
void aReadingOfVersion1GetsItsSensor() {
    // number 1, then -125 tenths of a degree, as version 1 wrote them
    byte[] version1 = HexFormat.of().parseHex("01f901");
    PacketBuffer in = PacketBuffer.wrapping(Unpooled.wrappedBuffer(version1));

    assertThat(OlderReadings.VERSION_1.decode(in))
            .isEqualTo(new Reading(1, -125, "main"));
    assertThat(in.readableBytes()).isZero();
}
