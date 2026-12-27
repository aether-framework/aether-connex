import de.splatgames.aether.connex.api.packet.PacketListener;

public interface LoginAnswerListener extends PacketListener {

    void onLoginAccepted(LoginAccepted answer);
}
