    private synchronized void keepAndSend(NumberedReading reading) {
        if (this.kept.size() >= MAX_KEPT) {
            this.kept.pollFirstEntry();
        }
        this.kept.put(reading.number(), reading);
        if (this.connection != null) {
            this.connection.send(reading);
        }
    }

    public synchronized void answered(NumberedAnswer answer) {
        NumberedReading reading = this.kept.remove(answer.number());
        if (reading != null && !answer.stored()) {
            LOG.log(System.Logger.Level.WARNING, "Not stored: " + reading);
        }
    }

    public synchronized void online(Connection connection) {
        this.connection = connection;
        this.kept.values().forEach(connection::send);
    }
}
