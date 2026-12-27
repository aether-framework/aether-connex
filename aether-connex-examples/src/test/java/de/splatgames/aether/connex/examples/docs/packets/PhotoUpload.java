package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;

import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Sends one photo and waits until the collector has it. */
public final class PhotoUpload {

    private PhotoUpload() {
    }

    // @start region="send-data-larger-than-a-frame-upload"
    public static void upload(InetSocketAddress collector, byte[] photo,
                              Duration forOneAnswer, Duration forThePhoto)
            throws Exception {
        long end = System.nanoTime() + forThePhoto.toNanos();
        BlockingQueue<Integer> answers = new ArrayBlockingQueue<>(2);
        Connection connection = Connex.client(PhotoProtocol.create(),
                collector, PhotoProtocol.MAX_FRAME_LENGTH,
                (phase, opened) -> new PhotoSender(opened, answers));
        try {
            PhotoPart part;
            int index = 0;
            do {
                part = PhotoPart.of(photo, index);
                connection.send(part);
                long wait = Math.min(forOneAnswer.toNanos(),
                        end - System.nanoTime());
                check(index, answers.poll(wait, TimeUnit.NANOSECONDS));
                index++;
            } while (!part.last());
        } finally {
            connection.close();
        }
    }
    // @end

    // @start region="send-data-larger-than-a-frame-check"
    private static void check(int sent, Integer answer)
            throws TimeoutException {
        if (answer == null) {
            throw new TimeoutException("no answer to part " + sent);
        }
        if (answer == PhotoSender.CLOSED) {
            throw new IllegalStateException("closed at part " + sent);
        }
        if (answer != sent) {
            throw new IllegalStateException(
                    "part " + sent + " was answered with " + answer);
        }
    }
    // @end
}
