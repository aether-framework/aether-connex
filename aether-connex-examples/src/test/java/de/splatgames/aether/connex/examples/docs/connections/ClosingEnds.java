package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** A close with a last packet, and a client that notices how its connection ends. */
final class ClosingEnds {

    private ClosingEnds() {
    }

    static void sayGoodbye(Connection connection) {
        // @start region="close-and-notice-a-close-last-packet"
        connection.send(new Reading(2, -118));
        connection.close();
        // @end
    }

    static void closeAndWait(Connection connection) throws InterruptedException {
        // @start region="close-and-notice-a-close-notice"
        CountDownLatch ended = new CountDownLatch(1);
        connection.onClose(gone -> {
            System.out.println("Connection ended");
            ended.countDown();
        });
        connection.close();
        if (!ended.await(5, TimeUnit.SECONDS)) {
            System.out.println("Still open after five seconds");
        }
        // @end
    }

    static void loginAndWaitForTheEnd(InetSocketAddress collector, Login login)
            throws IOException, InterruptedException {
        // @start region="close-and-notice-a-close-client"
        AtomicReference<String> reason =
                new AtomicReference<>("no reason received");
        CountDownLatch ended = new CountDownLatch(1);
        Connection connection = Connex.client(RefusalProtocol.create(),
                collector, StationProtocol.MAX_FRAME_LENGTH, (phase, self) ->
                        new ClosingStation(self, reason::set));
        connection.onClose(gone -> {
            System.out.println("Connection ended: " + reason.get());
            ended.countDown();
        });
        connection.send(login);
        // @end
        if (!ended.await(5, TimeUnit.SECONDS)) {
            connection.close();
        }
    }
}
