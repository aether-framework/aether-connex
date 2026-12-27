package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.login.LoginCheck;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingListener;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.util.function.Consumer;

/** Counts the readings of one station. */
// @start region="write-listeners-with-state-reporting"
public final class ReportingSession implements ReadingListener {

    private final Connection connection;
    private final Consumer<String> log;
    private int received;

    public ReportingSession(Connection connection, Consumer<String> log) {
        this.connection = connection;
        this.log = log;
    }

    @Override
    public void onReading(Reading reading) {
        this.received++;
        String station = this.connection.attributes().get(LoginCheck.STATION);
        this.log.accept(station + ": reading " + reading.number()
                + ", " + this.received + " so far");
        this.connection.send(new ReadingStored(reading.number()));
    }
}
// @end
