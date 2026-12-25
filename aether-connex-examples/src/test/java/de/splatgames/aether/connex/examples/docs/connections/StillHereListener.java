package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What an end does with a sign of life. */
// @start region="detect-a-silent-peer-listener"
public interface StillHereListener extends PacketListener {

    void onStillHere(StillHere sign);
}
// @end
