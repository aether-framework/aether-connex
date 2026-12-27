package de.splatgames.aether.connex.examples.docs.station;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the collector does with the packet of the phase {@code login}. */
public interface LoginListener extends PacketListener {

    void onLogin(Login login);
}
