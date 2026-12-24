package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhotoTest {

    // @start region="send-data-larger-than-a-frame-test"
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
    // @end

    @Test
    void onePartFitsIntoAFrame() {
        final Protocol protocol = Samples.protocol(3, PhotoPart.class, PhotoListener.class, PhotoPart.CODEC);
        try (Samples.End station = Samples.initiator(protocol, PhotoProtocol.MAX_FRAME_LENGTH)) {
            assertThat(Samples.bytes(station.sent(new PhotoPart(2_097_151, true, new byte[PhotoPart.MAX_BYTES]))))
                    .hasSize(2 + 1007);
        }
    }
}
