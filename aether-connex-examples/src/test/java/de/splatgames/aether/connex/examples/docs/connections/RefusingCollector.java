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

/** Tells an unknown station why it is disconnected. */
public final class RefusingCollector implements LoginListener, ReadingListener {

    private final Connection connection;
    private final Predicate<Login> known;

    public RefusingCollector(Connection connection, Predicate<Login> known) {
        this.connection = connection;
        this.known = known;
    }

    // @start region="close-and-notice-a-close-refuse"
    private boolean decided;

    @Override
    public void onLogin(Login login) {
        if (this.decided) {
            return;
        }
        this.decided = true;
        if (!this.known.test(login)) {
            this.connection.send(new LoginRefused("Unknown station or token"));
            this.connection.close();
            return;
        }
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
    }
    // @end

    @Override
    public void onReading(Reading reading) {
        this.connection.send(new ReadingStored(reading.number()));
    }
}
