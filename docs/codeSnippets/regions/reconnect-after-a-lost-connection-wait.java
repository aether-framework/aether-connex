private void connectLater() {
    this.worker.schedule(this::connect,
            waitMillis(this.failures.getAndIncrement()),
            TimeUnit.MILLISECONDS);
}

static long waitMillis(int failures) {
    long longest = Math.min(60_000, 500L << Math.min(failures, 7));
    return ThreadLocalRandom.current()
            .nextLong(longest / 2, longest + 1);
}
