package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.concurrent.atomic.LongAdder;

/** Counts the readings of one station without a lock, and those of all stations in a shared counter. */
// @start region="which-thread-runs-your-code-counter"
public final class ReadingCounter implements ReadingListener {

    private final Connection connection;
    private final LongAdder allStations; // shared by every connection
    private int thisStation;             // used by one thread only

    public ReadingCounter(Connection connection, LongAdder allStations) {
        this.connection = connection;
        this.allStations = allStations;
    }

    @Override
    public void onReading(Reading reading) {
        this.thisStation++;
        this.allStations.increment();
        this.connection.send(new ReadingStored(reading.number()));
    }

    public int thisStation() {
        return this.thisStation;
    }
}
// @end
