@Override
public void onLogin(Login login) {
    if (this.decided) {
        return;
    }
    this.decided = true;
    if (!this.known.test(login)) {
        this.connection.close();
        return;
    }
    boolean saidHello =
            this.connection.phase().equals(JoinedLaterProtocol.LOGIN_2);
    this.connection.send(new LoginAccepted(60));
    this.connection.enterPhase(saidHello
            ? JoinedLaterProtocol.REPORTING_2
            : JoinedLaterProtocol.REPORTING_1);
}
