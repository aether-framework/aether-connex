public final class ReadingCounter implements ReadingListener {

    private final Connection connection;
    private final LongAdder allStations; // shared by every connection
    private int thisStation;             // used by one thread only

    public ReadingCounter(Connection connection, LongAdder allStations) {
        this.connection = connection;
        this.allStations = allStations;
    }

    @Override
    public void onReading(Reading reading) {
        this.thisStation++;
        this.allStations.increment();
        this.connection.send(new ReadingStored(reading.number()));
    }

    public int thisStation() {
        return this.thisStation;
    }
}
