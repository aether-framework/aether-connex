package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

/** The server end that notes each sign of life. */
public final class WatchedCollector implements LoginListener, ReadingListener, StillHereListener {

    private final Connection connection;
    private final Heartbeat heartbeat;

    public WatchedCollector(Connection connection, Heartbeat heartbeat) {
        this.connection = connection;
        this.heartbeat = heartbeat;
    }

    @Override
    public void onLogin(Login login) {
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
    }

    @Override
    public void onReading(Reading reading) {
        this.connection.send(new ReadingStored(reading.number()));
    }

    // @start region="detect-a-silent-peer-heard"
    @Override
    public void onStillHere(StillHere sign) {
        this.heartbeat.heard(this.connection);
    }
    // @end
}
