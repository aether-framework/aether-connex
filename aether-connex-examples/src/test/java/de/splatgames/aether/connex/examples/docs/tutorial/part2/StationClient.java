package de.splatgames.aether.connex.examples.docs.tutorial.part2;

// @start region="tutorial-2-station-client"
import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public final class StationClient {

    public static void main(String[] args) throws Exception {
        run(new InetSocketAddress("localhost", 7070), "secret");
    }

    static void run(InetSocketAddress address, String token) throws Exception {
        var ready = new CompletableFuture<LoginAccepted>();
        var stored = new CompletableFuture<ReadingStored>();
        Connection collector = Connex.client(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, self) -> new Station(self, ready, stored::complete));
        collector.onClose(ended -> {
            var closed = new IOException("Closed by the collector.");
            ready.completeExceptionally(closed);
            stored.completeExceptionally(closed);
        });
        try {
            collector.send(new Login("north-pier", token));
            LoginAccepted accepted = ready.get(5, TimeUnit.SECONDS);
            System.out.println("Logged in, one reading every "
                    + accepted.secondsBetweenReadings() + " seconds.");

            collector.send(new Reading(1, -125));
            int number = stored.get(5, TimeUnit.SECONDS).number();
            System.out.println("Reading " + number + " is stored.");
        } catch (ExecutionException refused) {
            System.out.println(refused.getCause().getMessage());
        } finally {
            collector.close();
        }
    }
}
// @end
