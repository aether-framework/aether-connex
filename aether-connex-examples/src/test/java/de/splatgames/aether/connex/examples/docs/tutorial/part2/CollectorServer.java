package de.splatgames.aether.connex.examples.docs.tutorial.part2;

// @start region="tutorial-2-collector-server"
import de.splatgames.aether.connex.Connex;

import java.io.IOException;
import java.net.InetSocketAddress;

public final class CollectorServer {

    public static void main(String[] args) throws IOException {
        try (Connex.Server server = start(7070, CollectorServer::print)) {
            System.out.println("Listening on port "
                    + server.localAddress().getPort());
            System.out.println("Press Enter to stop.");
            IO.readln();
        }
    }

    static Connex.Server start(int port, ReadingStore store)
            throws IOException {
        return Connex.server(StationProtocol.create(),
                new InetSocketAddress("localhost", port),
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, station) -> new Collector(station, store));
    }

    static void print(String station, int number, int tenthsOfDegree) {
        System.out.println(station + ", reading " + number + ": "
                + tenthsOfDegree / 10.0 + " degrees");
    }
}
// @end
