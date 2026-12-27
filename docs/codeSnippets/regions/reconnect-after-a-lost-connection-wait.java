private synchronized void connectLater(Duration open) {
    this.failures = failuresAfter(this.failures, open);
    this.worker.schedule(this::connect, waitMillis(this.failures),
            TimeUnit.MILLISECONDS);
}

static int failuresAfter(int before, Duration open) {
    return open.compareTo(Duration.ofMinutes(1)) >= 0 ? 1 : before + 1;
}

static long waitMillis(int failures) {
    long longest = Math.min(60_000, 250L << Math.min(failures, 8));
    return ThreadLocalRandom.current()
            .nextLong(longest / 2, longest + 1);
}
