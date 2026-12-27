package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector does with a reading, whichever version it arrived in. */
public interface ReadingListener extends PacketListener {

    void onReading(Reading reading);
}
