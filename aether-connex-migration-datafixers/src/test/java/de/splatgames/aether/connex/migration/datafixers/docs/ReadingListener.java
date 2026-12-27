package de.splatgames.aether.connex.migration.datafixers.docs;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector does with a reading. */
public interface ReadingListener extends PacketListener {

    void onReading(Reading reading);
}
