public final class OpenDoors extends ReportingListenerAdapter {

    private final Consumer<StationStatus> alarm;

    public OpenDoors(Consumer<StationStatus> alarm) {
        this.alarm = alarm;
    }

    @Override
    public void onStatus(StationStatus status) {
        if (status.doorOpen()) {
            this.alarm.accept(status);
        }
    }
}
