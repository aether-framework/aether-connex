package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.PipelineSlots;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import io.netty.channel.Channel;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Stands before the listeners of a server: limits the connections, and ends those that do not log in. */
// @start region="put-server-doorkeeper"
public final class Doorkeeper implements ListenerFactory, AutoCloseable {

    private static final ConnectionAttributes.Key<Boolean> SEEN =
            ConnectionAttributes.Key.of("seen", Boolean.class);

    private final ScheduledThreadPoolExecutor timer =
            new ScheduledThreadPoolExecutor(1);
    private final ConnectionLimits limits;
    private final Duration loginTime;
    private final Set<PhaseId> afterLogin;
    private final ListenerFactory listeners;

    public Doorkeeper(ConnectionLimits limits, Duration loginTime,
                      Set<PhaseId> afterLogin, ListenerFactory listeners) {
        this.limits = limits;
        this.loginTime = loginTime;
        this.afterLogin = Set.copyOf(afterLogin);
        this.listeners = listeners;
        this.timer.setRemoveOnCancelPolicy(true);
    }

    // @end
    // @start region="put-server-doorkeeper-factory"
    @Override
    public PacketListener listenerFor(PhaseId phase, Connection connection) {
        try {
            if (connection.attributes().get(SEEN) == null) {
                connection.attributes().set(SEEN, true);
                letIn(connection);
            }
            return this.listeners.listenerFor(phase, connection);
        } catch (RuntimeException failure) {
            this.limits.release(connection);
            throw failure;
        }
    }

    private void letIn(Connection connection) {
        if (!this.limits.admit(connection)) {
            connection.close();
            return;
        }
        ScheduledFuture<?> deadline = this.timer.schedule(() -> {
            if (!this.afterLogin.contains(connection.phase())) {
                connection.close();
            }
        }, this.loginTime.toMillis(), TimeUnit.MILLISECONDS);
        connection.onClose(closed -> deadline.cancel(false));
    }
    // @end

    // @start region="put-server-doorkeeper-close"
    @Override
    public void close() {
        this.timer.shutdownNow();
    }
    // @end

    // @start region="load-balancer-watch"
    /** Closes a channel that has no protocol when the time is up. */
    public void watch(Channel accepted) {
        ScheduledFuture<?> deadline = this.timer.schedule(() -> {
            if (accepted.pipeline()
                    .get(PipelineSlots.PACKET_DISPATCHER) == null) {
                accepted.close();
            }
        }, this.loginTime.toMillis(), TimeUnit.MILLISECONDS);
        accepted.closeFuture().addListener(closed -> deadline.cancel(false));
    }
    // @end
}
