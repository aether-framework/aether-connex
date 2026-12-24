package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Consumer;

/** Wraps the listeners of one end, so that the end of each connection is written down with its phase. */
final class WatchedEnd {

    private WatchedEnd() {
    }

    // @start region="find-out-watch-end"
    static ListenerFactory watched(String end, ListenerFactory listeners,
                                   Consumer<String> log) {
        return (phase, connection) -> {
            if (phase.equals(StationProtocol.LOGIN)) {
                connection.onClose(closed -> log.accept(
                        end + ": closed in phase " + closed.phase().name()));
            }
            return listeners.listenerFor(phase, connection);
        };
    }
    // @end
}
