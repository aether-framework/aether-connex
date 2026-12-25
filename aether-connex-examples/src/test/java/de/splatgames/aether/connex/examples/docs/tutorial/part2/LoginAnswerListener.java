package de.splatgames.aether.connex.examples.docs.tutorial.part2;

// @start region="tutorial-2-login-answer-listener"
import de.splatgames.aether.connex.api.packet.PacketListener;

public interface LoginAnswerListener extends PacketListener {

    void onLoginAccepted(LoginAccepted answer);
}
// @end
