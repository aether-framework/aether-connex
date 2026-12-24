package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.function.Consumer;

/** Stores readings until a station sends too many of them. */
public final class LimitedReports implements ReadingListener {

    private final ReadingRate rate = new ReadingRate();
    private final Connection connection;
    private final Consumer<Reading> store;

    public LimitedReports(Connection connection, Consumer<Reading> store) {
        this.connection = connection;
        this.store = store;
    }

    // @start region="hostile-peer-limited-listener"
    @Override
    public void onReading(Reading reading) {
        if (!this.rate.allows(System.nanoTime())) {
            this.connection.close();
            return;
        }
        this.store.accept(reading);
        this.connection.send(new ReadingStored(reading.number()));
    }
    // @end
}
