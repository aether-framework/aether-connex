@Override
public void onLogin(Login login) {
    if (!this.known.test(login)) {
        this.connection.send(new LoginRefused("Unknown station or token"));
        this.connection.close();
        return;
    }
    this.connection.send(new LoginAccepted(60));
    this.connection.enterPhase(StationProtocol.REPORTING);
}
