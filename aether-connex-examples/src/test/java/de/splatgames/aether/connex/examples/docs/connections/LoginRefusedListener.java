package de.splatgames.aether.connex.examples.docs.connections;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What a station does when its login is refused. */
// @start region="close-and-notice-a-close-refused-listener"
public interface LoginRefusedListener extends PacketListener {

    void onLoginRefused(LoginRefused refusal);
}
// @end
