@Test
void theLimitCountsBytes() {
    byte[] unsigned = {};
    String longest = "\u00f6".repeat(100);    // 100 characters, 200 bytes
    PacketBuffer bytes = PacketBuffer.wrapping(Unpooled.buffer());
    Notice.CODEC.encode(bytes,
            new Notice(Severity.INFO, longest, unsigned));
    assertThat(Notice.CODEC.decode(bytes).text()).isEqualTo(longest);
    assertThatThrownBy(() ->
            new Notice(Severity.INFO, longest + "!", unsigned))
            .isInstanceOf(IllegalArgumentException.class);
}
