package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingAnswerListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

/** The client end that notes each sign of life. */
public final class WatchedStation implements LoginAnswerListener, ReadingAnswerListener, StillHereListener {

    private final Connection connection;
    private final Heartbeat heartbeat;
    private final Runnable signSeen;

    public WatchedStation(Connection connection, Heartbeat heartbeat) {
        this(connection, heartbeat, () -> { });
    }

    WatchedStation(Connection connection, Heartbeat heartbeat, Runnable signSeen) {
        this.connection = connection;
        this.heartbeat = heartbeat;
        this.signSeen = signSeen;
    }

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
    }

    @Override
    public void onReadingStored(ReadingStored answer) {
        // This station does not wait for the answer.
    }

    @Override
    public void onStillHere(StillHere sign) {
        this.heartbeat.heard(this.connection);
        this.signSeen.run();
    }
}
