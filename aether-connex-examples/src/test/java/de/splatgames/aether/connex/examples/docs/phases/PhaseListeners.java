package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Consumer;

/** One listener for each phase, at each end. */
public final class PhaseListeners {

    private PhaseListeners() {
    }

    // @start region="move-to-the-next-phase-listeners"
    public static ListenerFactory collector(Consumer<String> log) {
        return (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                ? new CollectorLogin(connection, log)
                : new CollectorReports(connection, log);
    }

    public static ListenerFactory station(Consumer<String> log) {
        return (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                ? new StationLogin(connection, log)
                : new StationReports(log);
    }
    // @end
}
