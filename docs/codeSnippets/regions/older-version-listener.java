@Override
public void onReading(Reading reading) {
    this.store.accept(reading);
    this.connection.send(new ReadingStored(reading.number(), 60));
}
