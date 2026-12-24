@Override
public void onLogin(Login login) {
    if (this.decided) {
        return;
    }
    this.decided = true;
    if (!this.lookUp.test(login)) {
        this.connection.close();
        return;
    }
    this.connection.attributes()
            .set(LoginCheck.STATION, login.station());
    this.connection.send(new LoginAccepted(60));
    this.connection.requestPhase(StationProtocol.REPORTING);
}
