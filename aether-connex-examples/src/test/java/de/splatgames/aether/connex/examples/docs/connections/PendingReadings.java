package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.examples.docs.station.Reading;
import de.splatgames.aether.connex.examples.docs.station.ReadingStored;

import java.io.IOException;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/** Hands each answer of the collector back to the caller that sent the reading. One object for each connection. */
// @start region="wait-for-an-answer-pending"
public final class PendingReadings {

    private static final int MAX_PENDING = 100;
    private static final int NUMBERS = 2_097_152;

    private final Map<Integer, CompletableFuture<ReadingStored>> pending =
            new HashMap<>();
    private final Duration limit;
    private int next;
    private boolean closed;

    public PendingReadings(Duration limit) {
        this.limit = limit;
    }
    // @end

    // @start region="wait-for-an-answer-report"
    public CompletableFuture<ReadingStored> report(Connection connection,
                                                   int tenthsOfDegree) {
        CompletableFuture<ReadingStored> answer = new CompletableFuture<>();
        int number;
        synchronized (this) {
            if (this.closed || this.pending.size() >= MAX_PENDING) {
                return CompletableFuture.failedFuture(new IOException(
                        this.closed ? "Connection closed" : "Too many"));
            }
            number = this.next;
            this.next = (this.next + 1) % NUMBERS;
            this.pending.put(number, answer);
        }
        answer.orTimeout(this.limit.toMillis(), TimeUnit.MILLISECONDS)
                .whenComplete((stored, failure) -> remove(number));
        connection.send(new Reading(number, tenthsOfDegree));
        return answer;
    }
    // @end

    // @start region="wait-for-an-answer-complete"
    public void answered(ReadingStored stored) {
        CompletableFuture<ReadingStored> answer = remove(stored.number());
        if (answer != null) {
            answer.complete(stored);
        }
    }

    public void connectionClosed() {
        List<CompletableFuture<ReadingStored>> open;
        synchronized (this) {
            this.closed = true;
            open = List.copyOf(this.pending.values());
        }
        IOException reason = new IOException("Connection closed");
        open.forEach(answer -> answer.completeExceptionally(reason));
    }

    private synchronized CompletableFuture<ReadingStored> remove(int number) {
        return this.pending.remove(number);
    }
    // @end

    synchronized int size() {
        return this.pending.size();
    }
}
