public final class ReportingSession implements ReadingListener {

    private final Connection connection;
    private final Consumer<String> log;
    private int received;

    public ReportingSession(Connection connection, Consumer<String> log) {
        this.connection = connection;
        this.log = log;
    }

    @Override
    public void onReading(Reading reading) {
        this.received++;
        String station = this.connection.attributes().get(LoginSession.STATION);
        this.log.accept(station + ": reading " + reading.number()
                + ", " + this.received + " so far");
        this.connection.send(new ReadingStored(reading.number()));
    }
}
