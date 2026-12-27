package de.splatgames.aether.connex.examples.docs.packets.annotated;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link SensorReport}. */
public interface SensorListener extends PacketListener {

    void onReport(SensorReport report);
}
