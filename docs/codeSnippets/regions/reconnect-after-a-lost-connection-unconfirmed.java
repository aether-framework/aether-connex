public final class UnconfirmedReadings {

    private static final int MAX_KEPT = 1_000;

    private final SequencedMap<Integer, Reading> kept =
            new LinkedHashMap<>();
    private Connection connection;

    public synchronized void report(Reading reading) {
        if (this.kept.size() >= MAX_KEPT) {
            this.kept.pollFirstEntry();
        }
        this.kept.put(reading.number(), reading);
        if (this.connection != null) {
            this.connection.send(reading);
        }
    }

    public synchronized void stored(ReadingStored answer) {
        this.kept.remove(answer.number());
    }

    public synchronized void online(Connection connection) {
        this.connection = connection;
        this.kept.values().forEach(connection::send);
    }
}
