package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/** Stands before the listeners of a server: limits the connections, and ends those that do not log in. */
// @start region="put-server-doorkeeper"
public final class Doorkeeper implements ListenerFactory, AutoCloseable {

    private final ScheduledExecutorService timer =
            Executors.newSingleThreadScheduledExecutor();
    private final ConnectionLimits limits;
    private final Duration loginTime;
    private final ListenerFactory listeners;

    public Doorkeeper(ConnectionLimits limits, Duration loginTime,
                      ListenerFactory listeners) {
        this.limits = limits;
        this.loginTime = loginTime;
        this.listeners = listeners;
    }

    // @end
    // @start region="put-server-doorkeeper-factory"
    @Override
    public PacketListener listenerFor(PhaseId phase, Connection connection) {
        if (phase.equals(StationProtocol.LOGIN)) {
            if (this.limits.admit(connection)) {
                closeWithoutLogin(connection);
            } else {
                connection.close();
            }
        }
        return this.listeners.listenerFor(phase, connection);
    }

    private void closeWithoutLogin(Connection connection) {
        ScheduledFuture<?> deadline = this.timer.schedule(() -> {
            if (connection.phase().equals(StationProtocol.LOGIN)) {
                connection.close();
            }
        }, this.loginTime.toMillis(), TimeUnit.MILLISECONDS);
        connection.onClose(closed -> deadline.cancel(false));
    }

    @Override
    public void close() {
        this.timer.shutdownNow();
    }
    // @end
}
