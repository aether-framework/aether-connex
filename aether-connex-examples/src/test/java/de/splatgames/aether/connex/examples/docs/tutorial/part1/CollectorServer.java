package de.splatgames.aether.connex.examples.docs.tutorial.part1;

// @start region="tutorial-1-collector-server"
import de.splatgames.aether.connex.Connex;

import java.io.IOException;
import java.net.InetSocketAddress;

public final class CollectorServer {

    public static void main(String[] args) throws IOException {
        try (Connex.Server server = start(7070)) {
            System.out.println("Listening on port "
                    + server.localAddress().getPort());
            System.out.println("Press Enter to stop.");
            IO.readln();
        }
    }

    static Connex.Server start(int port) throws IOException {
        return Connex.server(StationProtocol.create(),
                new InetSocketAddress("localhost", port),
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, station) -> (ReadingListener) reading -> {
                    System.out.println("Reading " + reading.number() + ": "
                            + reading.tenthsOfDegree() / 10.0 + " degrees");
                    station.send(new ReadingStored(reading.number()));
                });
    }
}
// @end
