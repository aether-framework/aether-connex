package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** The client end of the offloaded protocol. */
public record OffloadedStation(CompletableFuture<LoginAccepted> ready, Consumer<ReadingStored> stored)
        implements LoginAnswerListener, ReadingAnswerListener {

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.ready.complete(answer);
    }

    @Override
    public void onReadingStored(ReadingStored answer) {
        this.stored.accept(answer);
    }

    // @start region="run-slow-work-off-the-event-loop-client"
    public static Connection logIn(Protocol protocol,
                                   InetSocketAddress address,
                                   Consumer<ReadingStored> stored)
            throws Exception {
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        Connection connection = Connex.client(protocol, address,
                StationProtocol.MAX_FRAME_LENGTH,
                (phase, c) -> new OffloadedStation(ready, stored));
        try {
            connection.send(new Login("north-pier", "secret"));
            connection.enterPhase(StationProtocol.REPORTING);
            ready.get(5, TimeUnit.SECONDS);
            return connection;
        } catch (Exception noAnswer) {
            connection.close();
            throw noAnswer;
        }
    }
    // @end
}
