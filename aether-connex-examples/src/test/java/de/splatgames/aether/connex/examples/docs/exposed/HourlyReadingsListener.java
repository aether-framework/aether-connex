package de.splatgames.aether.connex.examples.docs.exposed;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector does with the temperatures of a day. */
public interface HourlyReadingsListener extends PacketListener {

    void onHourlyReadings(HourlyReadings readings);
}
