package de.splatgames.aether.connex.examples.docs.reference;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.function.Consumer;

/** The server program of the station example. */
// @start region="station-example-collector-program"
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
