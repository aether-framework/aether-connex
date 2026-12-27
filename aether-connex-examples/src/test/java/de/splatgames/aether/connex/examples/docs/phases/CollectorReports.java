package de.splatgames.aether.connex.examples.docs.phases;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.function.Consumer;

/** The collector during {@code reporting}. */
public record CollectorReports(Connection connection, Consumer<String> log) implements ReadingListener {

    @Override
    public void onReading(final Reading reading) {
        this.log.accept("Reading " + reading.number() + ": " + reading.tenthsOfDegree() / 10.0 + " degrees");
        this.connection.send(new ReadingStored(reading.number()));
    }
}
