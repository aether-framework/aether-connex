package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.login.LoginCheck;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import java.util.function.Predicate;

/** Both ends of a station whose readings survive a lost connection. */
final class NumberedEnds {

    private NumberedEnds() {
    }

    static Connex.Server server(InetSocketAddress address, Predicate<Login> known, ReadingStore store)
            throws IOException {
        // @start region="reconnect-after-a-lost-connection-server"
        Connex.Server server = Connex.server(NumberedProtocol.create(),
                address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, connection) -> phase.equals(StationProtocol.LOGIN)
                        ? new LoginCheck(connection, known)
                        : new NumberedSession(connection, store));
        // @end
        return server;
    }

    static StationLink reportOne(String host, int port, Path folder, Login login) throws IOException {
        // @start region="reconnect-after-a-lost-connection-use"
        UnconfirmedReadings readings = new UnconfirmedReadings(
                new ReadingNumbers(folder.resolve("next-number")));
        StationLink link = new StationLink(host, port, login, readings);
        readings.report(-125);
        // @end
        return link;
    }
}
