package de.splatgames.aether.connex.examples.docs.generated;

import de.splatgames.aether.connex.api.annotation.ListenerAdapter;
import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector receives in the phase reporting. */
// @start region="handle-only-some-packets-listener"
@ListenerAdapter
public interface ReportingListener extends PacketListener {

    void onReading(Reading reading);

    void onStatus(StationStatus status);

    void onBatch(ReadingBatch batch);
}
// @end
