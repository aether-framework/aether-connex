    private synchronized boolean admit(Connection connection) {
        if (!this.stopping && this.open.add(connection)) {
            connection.onClose(this.open::remove);
        }
        return !this.stopping;
    }

    @Override
    public void close() {
        synchronized (this) {
            this.stopping = true;
        }
        this.server.close();
        this.open.forEach(Connection::close);
        long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        try {
            while (!this.open.isEmpty() && System.nanoTime() < end) {
                Thread.sleep(10);
            }
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
        }
    }
}
