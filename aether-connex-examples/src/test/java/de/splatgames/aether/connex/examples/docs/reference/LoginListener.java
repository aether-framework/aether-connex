package de.splatgames.aether.connex.examples.docs.reference;

// @start region="station-example-login-listener"
import de.splatgames.aether.connex.api.packet.PacketListener;

public interface LoginListener extends PacketListener {

    void onLogin(Login login);
}
// @end
