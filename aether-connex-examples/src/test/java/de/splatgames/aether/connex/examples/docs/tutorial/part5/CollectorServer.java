package de.splatgames.aether.connex.examples.docs.tutorial.part5;

// @start region="tutorial-5-collector-server"
import de.splatgames.aether.connex.Connex;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;

public final class CollectorServer {

    public static void main(String[] args) throws IOException {
        ReadingStore store = new ReadingFile(Path.of("readings.csv"));
        try (Connex.Server server = start(7070, store)) {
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
}
// @end
