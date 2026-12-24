package de.splatgames.aether.connex.examples.docs.threads;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** Sends readings of the station, and never has more than 16 of them without an answer. */
// @start region="when-packets-arrive-too-fast-paced"
public final class PacedReporter {

    private final BlockingQueue<Reading> unanswered =
            new ArrayBlockingQueue<>(16);
    private final Connection connection;

    public PacedReporter(Connection connection) {
        this.connection = connection;
    }

    /** Called by one thread of the application, never by a listener. */
    public void report(Reading reading)
            throws IOException, InterruptedException {
        if (!this.unanswered.offer(reading, 5, TimeUnit.SECONDS)) {
            this.connection.close();
            throw new IOException("No reading was stored for 5 seconds.");
        }
        this.connection.send(reading);
    }

    /** Called by the listener for each answer. */
    public void stored(ReadingStored answer) {
        Reading oldest = this.unanswered.poll();
        if (oldest == null || oldest.number() != answer.number()) {
            this.connection.close();
        }
    }
}
// @end
