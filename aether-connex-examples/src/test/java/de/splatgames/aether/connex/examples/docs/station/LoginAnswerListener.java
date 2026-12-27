package de.splatgames.aether.connex.examples.docs.station;

import de.splatgames.aether.connex.api.packet.PacketListener;

/** What the station does with the answer to its login. */
public interface LoginAnswerListener extends PacketListener {

    void onLoginAccepted(LoginAccepted answer);
}
