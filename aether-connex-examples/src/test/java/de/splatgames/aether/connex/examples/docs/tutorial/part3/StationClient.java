package de.splatgames.aether.connex.examples.docs.tutorial.part3;

// @start region="tutorial-3-station-client"
import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

public final class StationClient {

    /** Measured while there was no connection: readings 1 to 4. */
    private static final List<Integer> KEPT = List.of(-98, -104, -111, -119);
    private static final int LAST_NUMBER = KEPT.size() + 1;

    public static void main(String[] args) throws Exception {
        run(new InetSocketAddress("localhost", 7070), "secret");
    }

    static void run(InetSocketAddress address, String token) throws Exception {
        var ready = new CompletableFuture<LoginAccepted>();
        var stored = new CompletableFuture<ReadingStored>();
        Connection collector = Connex.client(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, self) -> new Station(self, ready, answer -> {
                    if (answer.number() == LAST_NUMBER) {
                        stored.complete(answer);
                    }
                }));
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

            sendKept(collector);
            collector.send(new Reading(LAST_NUMBER, -125));
            stored.get(5, TimeUnit.SECONDS);
            System.out.println("All " + LAST_NUMBER + " readings are stored.");
        } catch (ExecutionException refused) {
            System.out.println(refused.getCause().getMessage());
        } finally {
            collector.close();
        }
    }

    private static void sendKept(Connection collector) {
        for (int from = 0; from < KEPT.size(); from += Report.MAX_READINGS) {
            int to = Math.min(from + Report.MAX_READINGS, KEPT.size());
            collector.send(new Report(from + 1, KEPT.subList(from, to)));
        }
    }
}
// @end
