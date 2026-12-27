package de.splatgames.aether.connex.examples.docs.login;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.function.Consumer;

/** The collector with every part of the login. */
public final class LoginServer {

    private LoginServer() {
    }

    // @start region="let-only-known-peers-in-server"
    public static Connex.Server start(InetSocketAddress address,
            Map<String, String> tokens, Consumer<String> log,
            ScheduledExecutorService timer, Duration limit)
            throws IOException {
        StationTokens stations = new StationTokens(tokens);
        return Connex.server(StationProtocol.create(), address,
                StationProtocol.MAX_FRAME_LENGTH,
                new LoginDeadline(stations::isKnown, log, timer, limit));
    }
    // @end
}
