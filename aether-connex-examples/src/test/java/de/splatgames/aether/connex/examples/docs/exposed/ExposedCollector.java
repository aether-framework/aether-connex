package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** A collector that strangers can reach, with its door. */
public final class ExposedCollector implements AutoCloseable {

    private final Doorkeeper door;
    private final Connex.Server server;

    // @start region="put-server-start"
    public ExposedCollector(InetSocketAddress address, Duration loginTime,
                            Predicate<Login> known, Consumer<Reading> store)
            throws IOException {
        this.door = new Doorkeeper(new ConnectionLimits(5_000, 20), loginTime,
                Set.of(StationProtocol.REPORTING),
                (phase, connection) -> new Collector(connection, known, store));
        this.server = Connex.server(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH, this.door);
    }

    @Override
    public void close() {
        this.server.close();
        this.door.close();
    }
    // @end

    public InetSocketAddress address() {
        return this.server.localAddress();
    }
}
