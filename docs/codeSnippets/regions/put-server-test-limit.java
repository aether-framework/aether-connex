@Test
void theTwentyFirstConnectionOfOneAddressIsClosed() throws Exception {
    try (ExposedCollector collector = collector(Duration.ofMinutes(1))) {
        List<Socket> open = new ArrayList<>();
        try {
            for (int i = 0; i < 21; i++) {
                open.add(connect(collector));
            }
            open.getLast().setSoTimeout(5_000);
            assertThat(open.getLast().getInputStream().read()).isEqualTo(-1);
        } finally {
            for (Socket socket : open) {
                socket.close();
            }
        }
    }
}
