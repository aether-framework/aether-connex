package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Consumer;

/** A station that sends its first readings from the listener, one of them too early. */
public final class EagerStation implements LoginAnswerListener, ReadingAnswerListener {

    private final Connection connection;
    private final Consumer<String> log;

    public EagerStation(Connection connection, Consumer<String> log) {
        this.connection = connection;
        this.log = log;
    }

    // @start region="send-packets-from-a-listener"
    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        try {
            this.connection.send(new Reading(1, -125));
        } catch (IllegalArgumentException tooEarly) {
            this.log.accept(tooEarly.getMessage());
        }
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.connection.send(new Reading(2, -118));
    }
    // @end

    @Override
    public void onReadingStored(ReadingStored answer) {
        this.log.accept("Stored " + answer.number());
    }
}
