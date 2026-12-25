package de.splatgames.aether.connex.examples.docs.testing;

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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

// @start region="test-that-a-packet-is-refused-connect"
class RefusedPacketTest extends EmbeddedProtocolTest {

    private final List<Login> logins = new CopyOnWriteArrayList<>();
    private final List<Reading> stored = new CopyOnWriteArrayList<>();
    private final CompletableFuture<Void> closed = new CompletableFuture<>();
    private final CompletableFuture<LoginAccepted> ready =
            new CompletableFuture<>();

    private void connectStation() {
        connect(StationProtocol.create(),
                (phase, connection) -> new Collector(connection,
                        this::isKnown, this.stored::add),
                (phase, connection) -> new Station(connection,
                        this.ready, answer -> { }),
                StationProtocol.MAX_FRAME_LENGTH);
        acceptorSide().onClose(ended -> this.closed.complete(null));
    }

    private boolean isKnown(Login login) {
        this.logins.add(login);
        return login.token().equals("secret");
    }
    // @end

    // @start region="test-that-a-packet-is-refused-phase"
    @Test
    void aReadingBeforeTheLoginClosesTheConnection() {
        connectStation();

        initiatorSide().enterPhase(StationProtocol.REPORTING);
        initiatorSide().send(new Reading(1, -125));

        awaitUntil(this.closed::isDone);
        assertEquals(List.of(), this.stored);
    }
    // @end

    // @start region="test-that-a-packet-is-refused-no-id"
    @Test
    void aReadingHasNoIdBeforeTheLogin() {
        connectStation();

        assertThrows(IllegalArgumentException.class,
                () -> initiatorSide().send(new Reading(1, -125)));
        assertEquals(List.of(), this.stored);
    }
    // @end

    // @start region="test-that-a-packet-is-refused-counterpart"
    @Test
    void theSameReadingAfterTheLoginIsStored() {
        connectStation();

        initiatorSide().send(new Login("north-pier", "secret"));
        awaitUntil(this.ready::isDone);
        initiatorSide().send(new Reading(1, -125));

        awaitUntil(() -> this.stored.size() == 1);
        assertFalse(this.closed.isDone());
    }
    // @end

    // @start region="test-that-a-packet-is-refused-token"
    @Test
    void aWrongTokenClosesTheConnection() {
        connectStation();

        initiatorSide().send(new Login("north-pier", "guessed"));

        awaitUntil(this.closed::isDone);
        assertEquals(1, this.logins.size());
        assertFalse(this.ready.isDone());
    }
    // @end

    // @start region="test-that-a-packet-is-refused-long-name"
    @Test
    void aNameThatIsTooLongNeverReachesTheListener() {
        connectStation();

        initiatorSide().send(new Login("x".repeat(65), "secret"));

        awaitUntil(this.closed::isDone);
        assertEquals(List.of(), this.logins);
    }
    // @end
}
