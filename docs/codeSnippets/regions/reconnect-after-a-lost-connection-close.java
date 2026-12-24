    private synchronized boolean keep(Connection opened) {
        if (this.closed) {
            opened.close();
            return false;
        }
        this.connection = opened;
        return true;
    }

    @Override
    public synchronized void close() {
        this.closed = true;
        this.worker.shutdownNow();
        if (this.connection != null) {
            this.connection.close();
        }
    }
}
