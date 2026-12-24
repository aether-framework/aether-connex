@Override
public PacketListener listenerFor(PhaseId phase, Connection connection) {
    try {
        if (connection.attributes().get(SEEN) == null) {
            connection.attributes().set(SEEN, true);
            letIn(connection);
        }
        return this.listeners.listenerFor(phase, connection);
    } catch (RuntimeException failure) {
        this.limits.release(connection);
        throw failure;
    }
}

private void letIn(Connection connection) {
    if (!this.limits.admit(connection)) {
        connection.close();
        return;
    }
    ScheduledFuture<?> deadline = this.timer.schedule(() -> {
        if (!this.afterLogin.contains(connection.phase())) {
            connection.close();
        }
    }, this.loginTime.toMillis(), TimeUnit.MILLISECONDS);
    connection.onClose(closed -> deadline.cancel(false));
}
