package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.login.LoginCheck;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** A collector with one listener for each phase. */
final class Sessions {

    private Sessions() {
    }

    static Connex.Server server(InetSocketAddress address, Predicate<Login> known, Consumer<String> log)
            throws IOException {
        // @start region="write-listeners-with-state-factory"
        Connex.Server server = Connex.server(StationProtocol.create(),
                address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                        ? new LoginCheck(connection, known)
                        : new ReportingSession(connection, log));
        // @end
        return server;
    }
}
