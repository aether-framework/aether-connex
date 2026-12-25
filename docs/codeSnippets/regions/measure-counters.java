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
