package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** A collector that accepts stations until it is closed. */
// @start region="start-and-stop-a-server-start"
public final class CollectorServer implements AutoCloseable {

    private final Set<Connection> open = ConcurrentHashMap.newKeySet();
    private final Connex.Server server;
    private boolean stopping;

    public CollectorServer(InetSocketAddress address,
                           Predicate<Login> known,
                           Consumer<Reading> store) throws IOException {
        this.server = Connex.server(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH, (phase, connection) -> {
                    if (!admit(connection)) {
                        connection.close();
                    }
                    return new Collector(connection, known, store);
                });
    }

    public InetSocketAddress address() {
        return this.server.localAddress();
    }
    // @end

    int size() {
        return this.open.size();
    }

    // @start region="start-and-stop-a-server-stop"
    private synchronized boolean admit(Connection connection) {
        if (!this.stopping && this.open.add(connection)) {
            connection.onClose(this.open::remove);
        }
        return !this.stopping;
    }

    @Override
    public void close() {
        synchronized (this) {
            this.stopping = true;
        }
        this.server.close();
        this.open.forEach(Connection::close);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try {
            while (!this.open.isEmpty() && System.nanoTime() < end) {
                Thread.sleep(10);
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }
}
// @end
