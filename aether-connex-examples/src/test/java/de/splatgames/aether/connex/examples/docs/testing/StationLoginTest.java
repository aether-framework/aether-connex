package de.splatgames.aether.connex.examples.docs.testing;

// @start region="test-a-conversation-without-a-socket-imports"
import de.splatgames.aether.connex.examples.docs.station.Collector;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.Station;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;
import de.splatgames.aether.connex.testkit.EmbeddedProtocolTest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
// @end

// @start region="test-a-conversation-without-a-socket-test"
class StationLoginTest extends EmbeddedProtocolTest {

    private final List<Reading> stored = new CopyOnWriteArrayList<>();
    private final CompletableFuture<LoginAccepted> ready =
            new CompletableFuture<>();

    @Test
    void aReadingIsStoredAfterTheLogin() {
        connect(StationProtocol.create(),
                (phase, connection) -> new Collector(connection,
                        login -> login.token().equals("secret"),
                        this.stored::add),
                (phase, connection) -> new Station(connection,
                        this.ready, answer -> { }),
                StationProtocol.MAX_FRAME_LENGTH);

        initiatorSide().send(new Login("north-pier", "secret"));
        awaitUntil(this.ready::isDone);
        awaitUntil(() -> acceptorSide().phase()
                .equals(StationProtocol.REPORTING));
        assertEquals(StationProtocol.REPORTING, initiatorSide().phase());

        initiatorSide().send(new Reading(1, -125));
        awaitUntil(() -> this.stored.size() == 1);
        assertEquals(new Reading(1, -125), this.stored.getFirst());
    }
}
// @end
