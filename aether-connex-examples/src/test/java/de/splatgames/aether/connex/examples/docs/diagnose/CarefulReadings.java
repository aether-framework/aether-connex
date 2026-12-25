package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.io.UncheckedIOException;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Confirms a reading only if it is stored, and stays connected if it is not. */
// @start region="handle-errors-careful-readings"
record CarefulReadings(Connection connection, Consumer<Reading> store,
                       BiConsumer<String, Throwable> log)
        implements ReadingListener {

    @Override
    public void onReading(Reading reading) {
        try {
            this.store.accept(reading);
        } catch (UncheckedIOException failure) {
            this.log.accept("Reading " + reading.number()
                    + " is not stored", failure);
            return;
        }
        this.connection.send(new ReadingStored(reading.number()));
    }
}
// @end
