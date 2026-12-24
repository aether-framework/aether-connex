package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.connection.ConnectionAttributes;
import de.splatgames.aether.connex.examples.docs.station.Login;
import de.splatgames.aether.connex.examples.docs.station.LoginAccepted;
import de.splatgames.aether.connex.examples.docs.station.LoginListener;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;
import de.splatgames.aether.connex.examples.docs.station.StationProtocol;

/** The server end of the offloaded protocol: asks a database that blocks. */
// @start region="run-slow-work-off-the-event-loop-server"
public final class DatabaseCollector
        implements LoginListener, ReadingListener {

    private static final ConnectionAttributes.Key<String> STATION =
            ConnectionAttributes.Key.of("station", String.class);

    private final Connection connection;
    private final StationDatabase database;
    private volatile boolean closed;
    private boolean decided;

    public DatabaseCollector(Connection connection,
                             StationDatabase database) {
        this.connection = connection;
        this.database = database;
        connection.onClose(ended -> this.closed = true);
    }

    @Override
    public void onLogin(Login login) {
        if (this.decided || this.closed) {
            return;
        }
        this.decided = true;
        if (!this.database.knows(login)) {
            this.connection.close();
            return;
        }
        this.connection.attributes().set(STATION, login.station());
        this.connection.requestPhase(StationProtocol.REPORTING);
        this.connection.send(new LoginAccepted(60));
    }

    @Override
    public void onReading(Reading reading) {
        String station = this.connection.attributes().get(STATION);
        this.database.insert(station, reading);
        this.connection.send(new ReadingStored(reading.number()));
    }
}
// @end
