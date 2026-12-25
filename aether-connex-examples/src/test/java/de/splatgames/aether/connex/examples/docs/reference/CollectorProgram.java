package de.splatgames.aether.connex.examples.docs.reference;

// @start region="station-example-collector-program"
import de.splatgames.aether.connex.Connex;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.function.Consumer;

public final class CollectorProgram {

    public static void main(String[] args) throws IOException {
        Connex.Server server = start(new InetSocketAddress(4100),
                reading -> System.out.println("Stored " + reading));
        Runtime.getRuntime().addShutdownHook(new Thread(server::close));
    }

    static Connex.Server start(InetSocketAddress address,
                               Consumer<Reading> store) throws IOException {
        Login known = new Login("north-pier", "secret");
        return Connex.server(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) ->
                        new Collector(connection, known::equals, store));
    }
}
// @end
