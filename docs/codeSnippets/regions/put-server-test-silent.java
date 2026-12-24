@Test
void aSilentConnectionIsClosed() throws Exception {
    try (ExposedCollector collector = collector(Duration.ofMillis(200));
         Socket silent = connect(collector)) {
        silent.setSoTimeout(5_000);
        assertThat(silent.getInputStream().read()).isEqualTo(-1);
    }
}
