package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.Connex;
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.protocol.DispatchMode;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** The client end, whose listeners stay on the event loop. */
// @start region="run-slow-work-off-the-event-loop-client"
public record OffloadedStation(Connection connection,
                               CompletableFuture<LoginAccepted> ready,
                               Consumer<ReadingStored> stored)
        implements LoginAnswerListener, ReadingAnswerListener {

    public static Connection logIn(InetSocketAddress address,
                                   Consumer<ReadingStored> stored)
            throws Exception {
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        Connection connection = Connex.client(
                OffloadedProtocol.create(DispatchMode.EVENT_LOOP),
                address, StationProtocol.MAX_FRAME_LENGTH,
                (phase, c) -> new OffloadedStation(c, ready, stored));
        try {
            connection.onClose(ended -> ready.completeExceptionally(
                    new IOException("Connection closed")));
            connection.send(new Login("north-pier", "secret"));
            ready.get(5, TimeUnit.SECONDS);
            return connection;
        } catch (Exception noAnswer) {
            connection.close();
            throw noAnswer;
        }
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.ready.complete(answer);
    }

    @Override
    public void onReadingStored(ReadingStored answer) {
        this.stored.accept(answer);
    }
}
// @end
