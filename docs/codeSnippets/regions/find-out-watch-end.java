static ListenerFactory watched(String end, ListenerFactory listeners,
                               Consumer<String> log) {
    return (phase, connection) -> {
        if (phase.equals(StationProtocol.LOGIN)) {
            connection.onClose(closed -> log.accept(
                    end + ": closed in phase " + closed.phase().name()));
        }
        return listeners.listenerFor(phase, connection);
    };
}
