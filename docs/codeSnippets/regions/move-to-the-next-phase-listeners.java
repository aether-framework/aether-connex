public static ListenerFactory collector(Consumer<String> log) {
    return (phase, connection) -> phase.equals(StationProtocol.LOGIN)
            ? new CollectorLogin(connection, log)
            : new CollectorReports(connection, log);
}

public static ListenerFactory station(Consumer<String> log) {
    return (phase, connection) -> phase.equals(StationProtocol.LOGIN)
            ? new StationLogin(connection, log)
            : new StationReports(log);
}
