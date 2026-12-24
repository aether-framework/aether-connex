record CarefulReadings(Connection connection, Consumer<Reading> store,
                       BiConsumer<String, Throwable> log)
        implements ReadingListener {

    @Override
    public void onReading(Reading reading) {
        try {
            this.store.accept(reading);
        } catch (UncheckedIOException failure) {
            this.log.accept("Reading " + reading.number()
                    + " is not stored", failure);
            return;
        }
        this.connection.send(new ReadingStored(reading.number()));
    }
}
