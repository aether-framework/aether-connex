package de.splatgames.aether.connex.examples.docs.reference;

// @start region="station-example-reading-listener"
import de.splatgames.aether.connex.api.packet.PacketListener;

public interface ReadingListener extends PacketListener {

    void onReading(Reading reading);
}
// @end
