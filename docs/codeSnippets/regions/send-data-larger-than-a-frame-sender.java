public final class PhotoSender implements PhotoAnswerListener {

    private final Connection connection;
    private final byte[] photo;
    private final CompletableFuture<Void> done;

    public PhotoSender(Connection connection, byte[] photo,
                       CompletableFuture<Void> done) {
        this.connection = connection;
        this.photo = photo;
        this.done = done;
        connection.onClose(closed -> done.completeExceptionally(
                new IllegalStateException("closed during the upload")));
    }

    @Override
    public void onPartStored(PartStored answer) {
        int next = (answer.index() + 1) * PhotoPart.MAX_BYTES;
        if (next >= this.photo.length) {
            this.done.complete(null);
        } else {
            this.connection.send(
                    PhotoPart.of(this.photo, answer.index() + 1));
        }
    }
}
