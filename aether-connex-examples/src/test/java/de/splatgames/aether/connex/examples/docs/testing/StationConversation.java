package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ListenerFactory;
import de.splatgames.aether.connex.api.registry.Protocol;
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** One conversation, written once and run by every tier. */
// @start region="test-over-a-real-connection-conversation"
interface StationConversation {

    void connect(Protocol protocol, ListenerFactory acceptor,
                 ListenerFactory initiator, int maxFrameLength);

    Connection acceptorSide();
    Connection initiatorSide();

    void awaitUntil(BooleanSupplier condition);

    @Test
    default void aReadingIsStoredAfterTheLogin() {
        List<Reading> stored = new CopyOnWriteArrayList<>();
        CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
        connect(StationProtocol.create(),
                (phase, connection) -> new Collector(connection,
                        login -> login.token().equals("secret"), stored::add),
                (phase, connection) -> new Station(connection, ready,
                        answer -> { }),
                StationProtocol.MAX_FRAME_LENGTH);

        initiatorSide().send(new Login("north-pier", "secret"));
        awaitUntil(ready::isDone);
        awaitUntil(() -> acceptorSide().phase()
                .equals(StationProtocol.REPORTING));
        initiatorSide().send(new Reading(1, -125));
        awaitUntil(() -> stored.size() == 1);
        assertEquals(new Reading(1, -125), stored.getFirst());
    }
}
// @end
