package de.splatgames.aether.connex.examples.docs.generated;

import java.util.function.Consumer;

/** Hears about the status of a station and nothing else. */
// @start region="handle-only-some-packets-subclass"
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
// @end
