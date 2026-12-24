@Test
void theLimitCountsBytes() {
    byte[] unsigned = {};
    String longest = "\u00f6".repeat(100);    // 100 characters, 200 bytes
    assertThat(new Notice(Severity.INFO, longest, unsigned).text())
            .isEqualTo(longest);
    assertThatThrownBy(() ->
            new Notice(Severity.INFO, longest + "!", unsigned))
            .isInstanceOf(IllegalArgumentException.class);
}
