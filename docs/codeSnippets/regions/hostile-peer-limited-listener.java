@Override
public void onReading(Reading reading) {
    if (!this.rate.allows(System.nanoTime())) {
        this.connection.close();
        return;
    }
    this.store.accept(reading);
    this.connection.send(new ReadingStored(reading.number()));
}
