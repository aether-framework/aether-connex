public void watch(Connection connection) {
    heard(connection);
    ScheduledFuture<?> beat = this.timer.scheduleAtFixedRate(
            () -> beat(connection), this.every.toMillis(),
            this.every.toMillis(), TimeUnit.MILLISECONDS);
    connection.onClose(ended -> beat.cancel(false));
}

public void heard(Connection connection) {
    connection.attributes().set(LAST_HEARD, System.nanoTime());
}

private void beat(Connection connection) {
    long silence = System.nanoTime()
            - connection.attributes().get(LAST_HEARD);
    if (silence > this.limit.toNanos()) {
        connection.close();
    } else {
        connection.send(new StillHere());
    }
}

@Override
public void close() {
    this.timer.shutdownNow();
}
