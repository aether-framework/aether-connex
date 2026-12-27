package de.splatgames.aether.connex.examples.docs.reference;

// @start region="station-example-login-answer-listener"
import de.splatgames.aether.connex.api.packet.PacketListener;

public interface LoginAnswerListener extends PacketListener {

    void onLoginAccepted(LoginAccepted answer);
}
// @end
