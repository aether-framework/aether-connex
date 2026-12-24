package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.registry.Protocol;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Sends one photo and waits until the collector has it. */
public final class PhotoUpload {

    private PhotoUpload() {
    }

    // @start region="send-data-larger-than-a-frame-upload"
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
    // @end
}
