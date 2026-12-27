package de.splatgames.aether.connex.examples.docs.tutorial.part4;

// @start region="tutorial-4-conversation-test"
import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.testkit.EmbeddedProtocolTest;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class ConversationTest extends EmbeddedProtocolTest {

    private final List<String> stored = new CopyOnWriteArrayList<>();
    private final List<ReadingStored> answers = new CopyOnWriteArrayList<>();
    private final CompletableFuture<LoginAccepted> ready =
            new CompletableFuture<>();
    private final CompletableFuture<Connection> closed =
            new CompletableFuture<>();

    @Test
    void aKnownStationReports() {
        connectBothEnds();
        logIn("secret");
        awaitUntil(ready::isDone);

        initiatorSide().send(new Reading(1, -125));
        initiatorSide().send(new Report(2, List.of(-119, 4)));
        awaitUntil(() -> answers.size() == 3);

        assertEquals(List.of("north-pier 1 -125", "north-pier 2 -119",
                "north-pier 3 4"), stored);
    }

    @Test
    void aWrongTokenClosesTheConnection() {
        connectBothEnds();
        logIn("guessed");
        awaitUntil(closed::isDone);

        assertFalse(ready.isDone());
    }

    @Test
    void aReadingBeforeTheLoginIsNotStored() {
        connectBothEnds();
        initiatorSide().enterPhase(StationProtocol.REPORTING);
        initiatorSide().send(new Reading(1, -125));
        awaitUntil(closed::isDone);

        assertEquals(List.of(), stored);
    }

    private void connectBothEnds() {
        ReadingStore store = (station, number, tenths) ->
                stored.add(station + " " + number + " " + tenths);
        connect(StationProtocol.create(),
                (phase, station) -> new Collector(station, store),
                (phase, self) -> new Station(self, ready, answers::add),
                StationProtocol.MAX_FRAME_LENGTH);
        acceptorSide().onClose(closed::complete);
    }

    private void logIn(String token) {
        initiatorSide().send(new Login("north-pier", token));
    }
}
// @end
