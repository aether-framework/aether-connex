package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.connection.Connection;

import java.io.ByteArrayOutputStream;
import java.util.function.Consumer;

/** The server end of an upload: joins the parts, up to a total that it chose itself. */
// @start region="send-data-larger-than-a-frame-receiver"
public final class PhotoReceiver implements PhotoListener {

    public static final int MAX_PHOTO_BYTES = 1024 * 1024;

    private final Connection connection;
    private final Consumer<byte[]> finished;
    private final ByteArrayOutputStream photo = new ByteArrayOutputStream();
    private int expected;

    public PhotoReceiver(Connection connection, Consumer<byte[]> finished) {
        this.connection = connection;
        this.finished = finished;
    }

    @Override
    public void onPhotoPart(PhotoPart part) {
        if (part.index() != this.expected || part.data().length == 0
                || part.data().length > MAX_PHOTO_BYTES - this.photo.size()) {
            this.connection.close();
            return;
        }
        this.photo.writeBytes(part.data());
        this.expected++;
        if (part.last()) {
            this.finished.accept(this.photo.toByteArray());
            this.photo.reset();
            this.expected = 0;
        }
        this.connection.send(new PartStored(part.index()));
    }
}
// @end
