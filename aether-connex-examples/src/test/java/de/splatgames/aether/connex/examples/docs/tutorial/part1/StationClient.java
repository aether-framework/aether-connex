package de.splatgames.aether.connex.examples.docs.tutorial.part1;

// @start region="tutorial-1-station-client"
import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

public final class StationClient {

    public static void main(String[] args) throws Exception {
        run(new InetSocketAddress("localhost", 7070));
    }

    static void run(InetSocketAddress address) throws Exception {
        var stored = new CompletableFuture<ReadingStored>();
        Connection collector = Connex.client(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, self) -> (ReadingAnswerListener) stored::complete);
        collector.onClose(ended -> stored.completeExceptionally(
                new IOException("Closed by the collector.")));
        try {
            collector.send(new Reading(1, -125));
            int number = stored.get(5, TimeUnit.SECONDS).number();
            System.out.println("Reading " + number + " is stored.");
        } finally {
            collector.close();
        }
    }
}
// @end
