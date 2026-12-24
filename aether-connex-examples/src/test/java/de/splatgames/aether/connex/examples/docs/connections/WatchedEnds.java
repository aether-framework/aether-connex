package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;

/** Both ends with a heartbeat. */
final class WatchedEnds {

    private WatchedEnds() {
    }

    static Connex.Server server(InetSocketAddress address, Heartbeat heartbeat) throws IOException {
        // @start region="detect-a-silent-peer-server"
        Connex.Server server = Connex.server(StillHereProtocol.create(),
                address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> {
                    if (phase.equals(StationProtocol.LOGIN)) {
                        heartbeat.watch(connection);
                    }
                    return new WatchedCollector(connection, heartbeat);
                });
        // @end
        return server;
    }

    static Connection client(InetSocketAddress address, Heartbeat heartbeat, Runnable signSeen) throws IOException {
        // @start region="detect-a-silent-peer-client"
        Connection connection = Connex.client(StillHereProtocol.create(),
                address, StationProtocol.MAX_FRAME_LENGTH, (phase, self) ->
                        new WatchedStation(self, heartbeat, signSeen));
        heartbeat.watch(connection);
        // @end
        return connection;
    }
}
