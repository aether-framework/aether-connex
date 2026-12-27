package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import org.junit.jupiter.api.Test;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PhotoTest {

    private static final InetSocketAddress ANY_PORT =
            new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);

    // @start region="send-data-larger-than-a-frame-test"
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
    // @end

    @Test
    void anAnswerWithAnotherNumberEndsTheUpload() throws Exception {
        final AtomicInteger received = new AtomicInteger();
        try (Connex.Server server = answering((part, connection) -> {
            received.incrementAndGet();
            connection.send(new PartStored(9));
        })) {
            assertThatThrownBy(() -> upload(server, 10, Duration.ofSeconds(10), Duration.ofMinutes(1)))
                    .isInstanceOf(IllegalStateException.class).hasMessage("part 0 was answered with 9");
            assertThat(received).hasValue(1);
        }
    }

    @Test
    void aSecondAnswerToOnePartEndsTheUpload() throws Exception {
        final AtomicInteger received = new AtomicInteger();
        try (Connex.Server server = answering((part, connection) -> {
            received.incrementAndGet();
            connection.send(new PartStored(part.index()));
            connection.send(new PartStored(part.index()));
        })) {
            assertThatThrownBy(() -> upload(server, 10, Duration.ofSeconds(10), Duration.ofMinutes(1)))
                    .isInstanceOf(IllegalStateException.class).hasMessage("part 1 was answered with 0");
            assertThat(received.get()).isLessThanOrEqualTo(2);
        }
    }

    @Test
    void aFloodOfAnswersEndsTheUpload() throws Exception {
        try (Connex.Server server = answering((part, connection) -> {
            for (int count = 0; count < 1_000; count++) {
                connection.send(new PartStored(part.index()));
            }
        })) {
            assertThatThrownBy(() -> upload(server, 10, Duration.ofSeconds(10), Duration.ofMinutes(1)))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aSlowNetworkMayTakeLongerThanTheLimitForOneAnswer() throws Exception {
        final Duration forOneAnswer = Duration.ofSeconds(3);
        final long start = System.nanoTime();
        try (Connex.Server server = answering((part, connection) -> later(400, () ->
                connection.send(new PartStored(part.index()))))) {
            upload(server, 10, forOneAnswer, Duration.ofMinutes(1));
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(forOneAnswer);
    }

    @Test
    void aSilentCollectorEndsTheUpload() throws Exception {
        try (Connex.Server server = answering((part, connection) -> { })) {
            assertThatThrownBy(() -> upload(server, 10, Duration.ofMillis(200), Duration.ofMinutes(1)))
                    .isInstanceOf(TimeoutException.class).hasMessage("no answer to part 0");
        }
    }

    @Test
    void theWholeUploadHasALimitToo() throws Exception {
        try (Connex.Server server = answering((part, connection) -> later(20, () ->
                connection.send(new PartStored(part.index()))))) {
            assertThatThrownBy(() -> upload(server, 100, Duration.ofSeconds(10), Duration.ofMillis(300)))
                    .isInstanceOf(TimeoutException.class);
        }
    }

    @Test
    void anEmptyPhotoIsRefused() throws Exception {
        final BlockingQueue<byte[]> photos = new LinkedBlockingQueue<>();
        try (Connex.Server server = PhotoCollector.start(ANY_PORT, photos::add)) {
            assertThatThrownBy(() -> upload(server, 0, Duration.ofSeconds(10), Duration.ofMinutes(1)))
                    .hasMessage("closed at part 0");
            assertThat(photos).isEmpty();
        }
    }

    @Test
    void onePartFitsIntoAFrame() {
        final Protocol protocol = Samples.protocol(3, PhotoPart.class, PhotoListener.class, PhotoPart.CODEC);
        try (Samples.End station = Samples.initiator(protocol, PhotoProtocol.MAX_FRAME_LENGTH)) {
            assertThat(Samples.bytes(station.sent(new PhotoPart(2_097_151, true, new byte[PhotoPart.MAX_BYTES]))))
                    .hasSize(2 + 1007);
        }
    }

    private static void upload(final Connex.Server server, final int parts, final Duration forOneAnswer,
                               final Duration forThePhoto) throws Exception {
        PhotoUpload.upload(server.localAddress(), new byte[parts * PhotoPart.MAX_BYTES], forOneAnswer, forThePhoto);
    }

    /** A collector that answers each part in its own way. */
    private static Connex.Server answering(final BiConsumer<PhotoPart, Connection> answer) throws Exception {
        return Connex.server(PhotoProtocol.create(), ANY_PORT, PhotoProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> (PhotoListener) part -> answer.accept(part, connection));
    }

    private static void later(final int milliseconds, final Runnable task) {
        CompletableFuture.delayedExecutor(milliseconds, TimeUnit.MILLISECONDS).execute(task);
    }
}
