package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link WindReading}. */
// @start region="write-a-packet-and-its-codec-listener"
public interface WindListener extends PacketListener {

    void onWind(WindReading packet);
}
// @end
