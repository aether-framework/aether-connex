package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

import java.util.function.Predicate;

/** The server end that keeps the stations it can reach. */
public final class IntervalCollector implements LoginListener, ReadingListener {

    private final Connection connection;
    private final Predicate<Login> known;
    private final OnlineStations stations;

    public IntervalCollector(Connection connection, Predicate<Login> known, OnlineStations stations) {
        this.connection = connection;
        this.known = known;
        this.stations = stations;
    }

    // @start region="send-to-many-connections-login"
    private boolean decided;

    @Override
    public void onLogin(Login login) {
        if (this.decided) {
            return;
        }
        this.decided = true;
        if (!this.known.test(login)
                || !this.stations.add(login.station(), this.connection)) {
            this.connection.close();
            return;
        }
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.stations.ready(this.connection);
    }
    // @end

    @Override
    public void onReading(Reading reading) {
        this.connection.send(new ReadingStored(reading.number()));
    }
}
