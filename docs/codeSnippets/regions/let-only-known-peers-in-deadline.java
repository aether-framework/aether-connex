public record LoginDeadline(Predicate<Login> known, Consumer<String> log,
                            ScheduledExecutorService timer, Duration limit)
        implements ListenerFactory {

    @Override
    public PacketListener listenerFor(PhaseId phase, Connection connection) {
        if (!phase.equals(StationProtocol.LOGIN)) {
            return new NamedReports(connection, this.log);
        }
        ScheduledFuture<?> deadline = this.timer.schedule(() -> {
            if (connection.phase().equals(StationProtocol.LOGIN)) {
                connection.close();
            }
        }, this.limit.toMillis(), TimeUnit.MILLISECONDS);
        connection.onClose(ended -> deadline.cancel(false));
        return new LoginCheck(connection, this.known);
    }
}
