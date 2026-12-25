@Override
public void onLoginRefused(LoginRefused refusal) {
    this.refused.accept(refusal.reason());
}
