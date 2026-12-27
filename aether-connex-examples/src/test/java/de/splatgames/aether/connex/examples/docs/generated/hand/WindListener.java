package de.splatgames.aether.connex.examples.docs.generated.hand;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** Receives {@link WindReading}. */
public interface WindListener extends PacketListener {

    void onWind(WindReading packet);
}
