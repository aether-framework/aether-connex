public interface LoginRefusedListener extends PacketListener {

    void onLoginRefused(LoginRefused refusal);
}
