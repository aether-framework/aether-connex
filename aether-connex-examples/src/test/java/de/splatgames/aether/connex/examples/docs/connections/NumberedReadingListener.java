package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector does with a numbered reading. */
// @start region="reconnect-after-a-lost-connection-reading-listener"
public interface NumberedReadingListener extends PacketListener {

    void onNumberedReading(NumberedReading reading);
}
// @end
