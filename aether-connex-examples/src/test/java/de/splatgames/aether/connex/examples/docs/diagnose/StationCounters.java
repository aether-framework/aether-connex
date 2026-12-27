package de.splatgames.aether.connex.examples.docs.diagnose;

import de.splatgames.aether.connex.api.connection.Connection;
import de.splatgames.aether.connex.api.diagnostic.DiagnosticCode;
import de.splatgames.aether.connex.examples.docs.station.Reading;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/** The numbers of one collector. Every event loop writes to them, so each number is a LongAdder. */
// @start region="measure-counters"
final class StationCounters {

    final LongAdder opened = new LongAdder();
    final LongAdder closed = new LongAdder();
    final LongAdder readings = new LongAdder();
    final Map<DiagnosticCode, LongAdder> refused =
            new ConcurrentHashMap<>();

    void connected(Connection connection) {
        this.opened.increment();
        connection.onClose(ended -> this.closed.increment());
    }

    void received(Reading reading) {
        this.readings.increment();
    }

    void refused(DiagnosticCode code) {
        this.refused.computeIfAbsent(code, first -> new LongAdder())
                .increment();
    }

    long open() {
        return this.opened.sum() - this.closed.sum();
    }
}
// @end
