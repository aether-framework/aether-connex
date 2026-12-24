public interface StationListener extends PacketListener {

    void onReading(Reading reading);

    void onStatus(StationStatus status);

    void onBatch(ReadingBatch batch);
}
