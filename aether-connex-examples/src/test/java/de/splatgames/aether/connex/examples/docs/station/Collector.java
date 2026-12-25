package de.splatgames.aether.connex.examples.docs.station;

import de.splatgames.aether.connex.api.connection.Connection;

import java.util.function.Consumer;
import java.util.function.Predicate;

/** The server end: checks each login, then hands every reading to the application. */
// @start region="station-collector"
public final class Collector implements LoginListener, ReadingListener {

    private final Connection connection;
    private final Predicate<Login> known;
    private final Consumer<Reading> store;
    private boolean decided;

    public Collector(Connection connection, Predicate<Login> known,
                     Consumer<Reading> store) {
        this.connection = connection;
        this.known = known;
        this.store = store;
    }

    @Override
    public void onLogin(Login login) {
        if (this.decided) {
            return;
        }
        this.decided = true;
        if (!this.known.test(login)) {
            this.connection.close();
            return;
        }
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
    }

    @Override
    public void onReading(Reading reading) {
        this.store.accept(reading);
        this.connection.send(new ReadingStored(reading.number()));
    }
}
// @end
