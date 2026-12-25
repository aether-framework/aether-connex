package de.splatgames.aether.connex.examples.docs.tutorial.part2;

// @start region="tutorial-2-login-listener"
import de.splatgames.aether.connex.api.packet.PacketListener;

public interface LoginListener extends PacketListener {

    void onLogin(Login login);
}
// @end
