package de.splatgames.aether.connex.examples.docs.login;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.packet.PacketListener;
import de.splatgames.aether.connex.api.protocol.PhaseId;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.time.Duration;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** The listeners of the collector, with a time limit for the login. */
// @start region="let-only-known-peers-in-deadline"
public record LoginDeadline(Predicate<Login> known, Consumer<String> log,
                            ScheduledExecutorService timer, Duration limit)
        implements ListenerFactory {

    @Override
    public PacketListener listenerFor(PhaseId phase, Connection connection) {
        if (!phase.equals(StationProtocol.LOGIN)) {
            return new NamedReports(connection, this.log);
        }
        ScheduledFuture<?> deadline = this.timer.schedule(() -> {
            if (connection.phase().equals(StationProtocol.LOGIN)) {
                connection.close();
            }
        }, this.limit.toMillis(), TimeUnit.MILLISECONDS);
        connection.onClose(ended -> deadline.cancel(false));
        return new LoginCheck(connection, this.known);
    }
}
// @end
