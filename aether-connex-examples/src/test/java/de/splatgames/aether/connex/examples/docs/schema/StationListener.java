package de.splatgames.aether.connex.examples.docs.schema;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector receives. */
// @start region="generate-code-from-a-schema-file-listener"
public interface StationListener extends PacketListener {

    void onReading(Reading reading);

    void onStatus(StationStatus status);

    void onBatch(ReadingBatch batch);
}
// @end
