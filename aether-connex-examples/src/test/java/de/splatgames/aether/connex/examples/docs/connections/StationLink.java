package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Keeps a station connected to its collector: connects, logs in, and starts again after each loss. */
// @start region="reconnect-after-a-lost-connection-class"
public final class StationLink implements AutoCloseable {

    private static final System.Logger LOG =
            System.getLogger(StationLink.class.getName());

    private final ScheduledThreadPoolExecutor worker =
            new ScheduledThreadPoolExecutor(1,
                    new ThreadPoolExecutor.DiscardPolicy());
    private final AtomicInteger failures = new AtomicInteger();
    private final Protocol protocol = StationProtocol.create();
    private final String host;
    private final int port;
    private final Login login;
    private final UnconfirmedReadings readings;
    private Connection connection;
    private boolean closed;

    public StationLink(String host, int port, Login login,
                       UnconfirmedReadings readings) {
        this.host = host;
        this.port = port;
        this.login = login;
        this.readings = readings;
        this.worker.execute(this::connect);
    }
    // @end

    // @start region="reconnect-after-a-lost-connection-connect"
    private void connect() {
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        Connection opened;
        try {
            opened = Connex.client(this.protocol,
                    new InetSocketAddress(this.host, this.port),
                    StationProtocol.MAX_FRAME_LENGTH, (phase, self) ->
                            new Station(self, ready, this.readings::stored));
        } catch (IOException | RuntimeException problem) {
            LOG.log(System.Logger.Level.WARNING, "No connection: " + problem);
            connectLater();
            return;
        }
        if (!keep(opened)) {
            return;
        }
        ready.orTimeout(5, TimeUnit.SECONDS).whenComplete((yes, failure) -> {
            if (failure != null) {
                opened.close();
                return;
            }
            this.failures.set(0);
            this.readings.online(opened);
        });
        opened.onClose(ended -> {
            ready.cancel(false);
            connectLater();
        });
        opened.send(this.login);
    }
    // @end

    // @start region="reconnect-after-a-lost-connection-wait"
    private void connectLater() {
        this.worker.schedule(this::connect,
                waitMillis(this.failures.getAndIncrement()),
                TimeUnit.MILLISECONDS);
    }

    static long waitMillis(int failures) {
        long longest = Math.min(60_000, 500L << Math.min(failures, 7));
        return ThreadLocalRandom.current()
                .nextLong(longest / 2, longest + 1);
    }
    // @end

    // @start region="reconnect-after-a-lost-connection-close"
    private synchronized boolean keep(Connection opened) {
        if (this.closed) {
            opened.close();
            return false;
        }
        this.connection = opened;
        return true;
    }

    @Override
    public synchronized void close() {
        this.closed = true;
        this.worker.shutdownNow();
        if (this.connection != null) {
            this.connection.close();
        }
    }
    // @end

    boolean isStopped() {
        return this.worker.isTerminated();
    }
}
