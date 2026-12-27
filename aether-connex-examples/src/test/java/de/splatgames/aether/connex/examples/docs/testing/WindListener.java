package de.splatgames.aether.connex.examples.docs.testing;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector does with a wind measurement. */
public interface WindListener extends PacketListener {

    void onWind(Wind wind);
}
