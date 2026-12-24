package de.splatgames.aether.connex.examples.docs.tutorial.part5;

import de.splatgames.aether.connex.api.packet.PacketListener;

public interface LoginListener extends PacketListener {

    void onLogin(Login login);
}
