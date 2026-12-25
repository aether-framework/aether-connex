package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;

/** Starts the collector whose listeners are allowed to block. */
// @start region="run-slow-work-off-the-event-loop-start"
public final class OffloadedServer {

    private OffloadedServer() {
    }

    public static Connex.Server start(InetSocketAddress address,
                                      StationDatabase database)
            throws IOException {
        return Connex.server(
                OffloadedProtocol.create(DispatchMode.ORDERED_OFFLOAD),
                address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) ->
                        new DatabaseCollector(connection, database));
    }
}
// @end
