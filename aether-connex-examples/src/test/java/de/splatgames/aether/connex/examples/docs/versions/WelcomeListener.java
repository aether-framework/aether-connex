package de.splatgames.aether.connex.examples.docs.versions;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the station does with the answer to its first packet. */
public interface WelcomeListener extends PacketListener {

    void onWelcome(Welcome welcome);
}
