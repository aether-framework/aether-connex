@Override
public PacketListener listenerFor(PhaseId phase, Connection connection) {
    if (phase.equals(StationProtocol.LOGIN)) {
        if (this.limits.admit(connection)) {
            closeWithoutLogin(connection);
        } else {
            connection.close();
        }
    }
    return this.listeners.listenerFor(phase, connection);
}

private void closeWithoutLogin(Connection connection) {
    ScheduledFuture<?> deadline = this.timer.schedule(() -> {
        if (connection.phase().equals(StationProtocol.LOGIN)) {
            connection.close();
        }
    }, this.loginTime.toMillis(), TimeUnit.MILLISECONDS);
    connection.onClose(closed -> deadline.cancel(false));
}

@Override
public void close() {
    this.timer.shutdownNow();
}
