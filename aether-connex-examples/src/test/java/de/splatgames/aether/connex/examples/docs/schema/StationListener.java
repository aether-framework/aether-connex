package de.splatgames.aether.connex.examples.docs.schema;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector receives. */
public interface StationListener extends PacketListener {

    void onReading(Reading reading);

    void onStatus(StationStatus status);

    void onBatch(ReadingBatch batch);
}
