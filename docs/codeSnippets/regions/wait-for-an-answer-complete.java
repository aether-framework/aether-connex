public void answered(ReadingStored stored) {
    CompletableFuture<ReadingStored> answer = remove(stored.number());
    if (answer != null) {
        answer.complete(stored);
    }
}

public void connectionClosed() {
    List<CompletableFuture<ReadingStored>> open;
    synchronized (this) {
        this.closed = true;
        open = List.copyOf(this.pending.values());
    }
    IOException reason = new IOException("Connection closed");
    open.forEach(answer -> answer.completeExceptionally(reason));
}

private synchronized CompletableFuture<ReadingStored> remove(int number) {
    return this.pending.remove(number);
}
