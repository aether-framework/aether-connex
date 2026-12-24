@Test
void aPhotoArrivesWhole() throws Exception {
    byte[] photo = new byte[100_000];
    new Random(1).nextBytes(photo);
    BlockingQueue<byte[]> photos = new LinkedBlockingQueue<>();
    try (Connex.Server server = collector(photos)) {
        PhotoUpload.upload(server.localAddress(), photo);
        assertThat(photos.poll(5, TimeUnit.SECONDS)).isEqualTo(photo);
    }
}

@Test
void aPhotoOverTheTotalIsRefused() throws Exception {
    byte[] photo = new byte[PhotoReceiver.MAX_PHOTO_BYTES + 1];
    BlockingQueue<byte[]> photos = new LinkedBlockingQueue<>();
    try (Connex.Server server = collector(photos)) {
        assertThatThrownBy(() ->
                PhotoUpload.upload(server.localAddress(), photo))
                .isInstanceOf(ExecutionException.class);
        assertThat(photos).isEmpty();
    }
}

private static Connex.Server collector(BlockingQueue<byte[]> photos)
        throws Exception {
    return Connex.server(PhotoProtocol.create(),
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0),
            PhotoProtocol.MAX_FRAME_LENGTH, (phase, connection) ->
                    new PhotoReceiver(connection, photos::add));
}
