package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.SequencedMap;

/** Keeps each reading until the collector has answered it, and sends the rest again after a loss. */
// @start region="reconnect-after-a-lost-connection-unconfirmed"
public final class UnconfirmedReadings {

    private static final System.Logger LOG =
            System.getLogger(UnconfirmedReadings.class.getName());
    private static final int MAX_KEPT = 1_000;

    private final SequencedMap<Long, NumberedReading> kept =
            new LinkedHashMap<>();
    private final ReadingNumbers numbers;
    private Connection connection;

    public UnconfirmedReadings(ReadingNumbers numbers) {
        this.numbers = numbers;
    }

    public void report(int tenthsOfDegree) throws IOException {
        keepAndSend(new NumberedReading(this.numbers.take(), tenthsOfDegree));
    }
    // @end

    synchronized int size() {
        return this.kept.size();
    }

    // @start region="reconnect-after-a-lost-connection-again"
    private synchronized void keepAndSend(NumberedReading reading) {
        if (this.kept.size() >= MAX_KEPT) {
            this.kept.pollFirstEntry();
        }
        this.kept.put(reading.number(), reading);
        if (this.connection != null) {
            this.connection.send(reading);
        }
    }

    public synchronized void answered(NumberedAnswer answer) {
        NumberedReading reading = this.kept.remove(answer.number());
        if (reading != null && !answer.stored()) {
            LOG.log(System.Logger.Level.WARNING, "Not stored: " + reading);
        }
    }

    public synchronized void online(Connection connection) {
        this.connection = connection;
        this.kept.values().forEach(connection::send);
    }
}
// @end
