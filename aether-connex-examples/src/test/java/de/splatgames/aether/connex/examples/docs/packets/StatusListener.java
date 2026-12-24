package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link StationStatus}. */
public interface StatusListener extends PacketListener {

    void onStatus(StationStatus packet);
}
