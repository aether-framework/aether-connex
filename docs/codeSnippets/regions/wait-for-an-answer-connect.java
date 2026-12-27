PendingReadings pending = new PendingReadings(Duration.ofSeconds(5));
CompletableFuture<LoginAccepted> ready = new CompletableFuture<>();
Connection connection = Connex.client(StationProtocol.create(),
        collector, StationProtocol.MAX_FRAME_LENGTH,
        (phase, self) -> new Station(self, ready, pending::answered));
try {
    connection.onClose(ended -> {
        ready.completeExceptionally(new IOException("Not logged in"));
        pending.connectionClosed();
    });
    connection.send(login);
    ready.get(5, TimeUnit.SECONDS);

    var first = pending.report(connection, -125);
    var second = pending.report(connection, -118);
    return List.of(first.get(), second.get());
} finally {
    connection.close();
}
