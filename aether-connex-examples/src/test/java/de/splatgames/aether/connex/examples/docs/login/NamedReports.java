package de.splatgames.aether.connex.examples.docs.login;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.function.Consumer;

/** The collector during {@code reporting}: it knows whose readings these are. */
// @start region="let-only-known-peers-in-reports"
public record NamedReports(Connection connection, Consumer<String> log)
        implements ReadingListener {

    @Override
    public void onReading(Reading reading) {
        String station = this.connection.attributes().get(LoginCheck.STATION);
        this.log.accept(station + ": reading " + reading.number());
        this.connection.send(new ReadingStored(reading.number()));
    }
}
// @end
