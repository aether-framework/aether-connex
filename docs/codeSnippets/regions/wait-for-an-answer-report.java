public CompletableFuture<ReadingStored> report(Connection connection,
                                               int tenthsOfDegree) {
    CompletableFuture<ReadingStored> answer = new CompletableFuture<>();
    int number;
    synchronized (this) {
        if (this.closed || this.pending.size() >= MAX_PENDING) {
            return CompletableFuture.failedFuture(new IOException(
                    this.closed ? "Connection closed" : "Too many"));
        }
        number = this.next;
        this.next = (this.next + 1) % NUMBERS;
        this.pending.put(number, answer);
    }
    answer.orTimeout(this.limit.toMillis(), TimeUnit.MILLISECONDS)
            .whenComplete((stored, failure) -> remove(number));
    connection.send(new Reading(number, tenthsOfDegree));
    return answer;
}
