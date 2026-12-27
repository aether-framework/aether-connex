public record NamedReports(Connection connection, Consumer<String> log)
        implements ReadingListener {

    @Override
    public void onReading(Reading reading) {
        String station = this.connection.attributes().get(LoginCheck.STATION);
        this.log.accept(station + ": reading " + reading.number());
        this.connection.send(new ReadingStored(reading.number()));
    }
}
