@Test
void aPhotoArrivesWhole() throws Exception {
    byte[] photo = new byte[100_000];
    new Random(1).nextBytes(photo);
    BlockingQueue<byte[]> photos = new LinkedBlockingQueue<>();
    try (var server = PhotoCollector.start(ANY_PORT, photos::add)) {
        PhotoUpload.upload(server.localAddress(), photo,
                Duration.ofSeconds(10), Duration.ofMinutes(5));
        assertThat(photos.poll(5, TimeUnit.SECONDS)).isEqualTo(photo);
    }
}

@Test
void aPhotoOverTheTotalIsRefused() throws Exception {
    byte[] photo = new byte[PhotoReceiver.MAX_PHOTO_BYTES + 1];
    BlockingQueue<byte[]> photos = new LinkedBlockingQueue<>();
    try (var server = PhotoCollector.start(ANY_PORT, photos::add)) {
        assertThatThrownBy(() -> PhotoUpload.upload(
                server.localAddress(), photo,
                Duration.ofSeconds(10), Duration.ofMinutes(5)))
                .hasMessage("closed at part 1048");
        assertThat(photos).isEmpty();
    }
}
