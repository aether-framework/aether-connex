static ListenerFactory listeners(StationCounters counters,
                                 Predicate<Login> known) {
    return (phase, connection) -> {
        if (phase.equals(StationProtocol.LOGIN)) {
            counters.connected(connection);
        }
        return new Collector(connection, known, counters::received);
    };
}
