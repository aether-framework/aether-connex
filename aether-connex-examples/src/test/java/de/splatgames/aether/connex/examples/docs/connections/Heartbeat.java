package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Sends signs of life on many connections and closes those whose peer sends none. */
// @start region="detect-a-silent-peer-heartbeat"
public final class Heartbeat implements AutoCloseable {

    private static final ConnectionAttributes.Key<Long> LAST_HEARD =
            ConnectionAttributes.Key.of("last-heard", Long.class);

    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor();
    private final Duration every;
    private final Duration limit;

    public Heartbeat(Duration every, Duration limit) {
        this.every = every;
        this.limit = limit;
    }
    // @end

    // @start region="detect-a-silent-peer-watch"
    public void watch(Connection connection) {
        heard(connection);
        ScheduledFuture<?> beat = this.timer.scheduleAtFixedRate(
                () -> beat(connection), this.every.toMillis(),
                this.every.toMillis(), TimeUnit.MILLISECONDS);
        connection.onClose(ended -> beat.cancel(false));
    }

    public void heard(Connection connection) {
        connection.attributes().set(LAST_HEARD, System.nanoTime());
    }

    private void beat(Connection connection) {
        long silence = System.nanoTime()
                - connection.attributes().get(LAST_HEARD);
        if (silence > this.limit.toNanos()) {
            connection.close();
        } else {
            connection.send(new StillHere());
        }
    }

    @Override
    public void close() {
        this.timer.shutdownNow();
    }
    // @end
}
