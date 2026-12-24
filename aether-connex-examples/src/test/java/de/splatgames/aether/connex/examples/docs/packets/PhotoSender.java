package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.connection.Connection;

import java.util.Arrays;
import java.util.concurrent.CompletableFuture;

/** The client end of an upload: sends the next part when the one before is stored. */
// @start region="send-data-larger-than-a-frame-sender"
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
            this.connection.send(part(this.photo, answer.index() + 1));
        }
    }

    public static PhotoPart part(byte[] photo, int index) {
        int from = index * PhotoPart.MAX_BYTES;
        int to = Math.min(from + PhotoPart.MAX_BYTES, photo.length);
        return new PhotoPart(index, to == photo.length,
                Arrays.copyOfRange(photo, from, to));
    }
}
// @end
