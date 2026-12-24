package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** A collector that accepts stations until it is closed. */
// @start region="start-and-stop-a-server-start"
public final class CollectorServer implements AutoCloseable {

    private final Set<Connection> open = ConcurrentHashMap.newKeySet();
    private final Connex.Server server;

    public CollectorServer(InetSocketAddress address,
                           Predicate<Login> known,
                           Consumer<Reading> store) throws IOException {
        this.server = Connex.server(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH, (phase, connection) -> {
                    if (this.open.add(connection)) {
                        connection.onClose(this.open::remove);
                    }
                    return new Collector(connection, known, store);
                });
    }

    public InetSocketAddress address() {
        return this.server.localAddress();
    }
    // @end

    // @start region="start-and-stop-a-server-stop"
    @Override
    public void close() {
        List<Connection> last = List.copyOf(this.open);
        CountDownLatch ended = new CountDownLatch(last.size());
        last.forEach(each -> each.onClose(gone -> ended.countDown()));
        this.server.close();
        try {
            ended.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }
    // @end
}
