public static void upload(InetSocketAddress collector, byte[] photo)
        throws Exception {
    CompletableFuture<Void> done = new CompletableFuture<>();
    Protocol protocol = PhotoProtocol.create();
    var connection = Connex.client(protocol, collector,
            PhotoProtocol.MAX_FRAME_LENGTH,
            (phase, opened) -> new PhotoSender(opened, photo, done));
    try {
        connection.send(PhotoSender.part(photo, 0));
        done.get(30, TimeUnit.SECONDS);
    } finally {
        connection.close();
    }
}
