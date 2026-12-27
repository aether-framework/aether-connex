package de.splatgames.aether.connex.examples.docs.packets;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link TimedReading}. */
public interface TimedReadingListener extends PacketListener {

    void onTimedReading(TimedReading packet);
}
