private boolean decided;

@Override
public void onLogin(Login login) {
    if (this.decided) {
        return;
    }
    this.decided = true;
    if (!this.known.test(login)
            || !this.stations.add(login.station(), this.connection)) {
        this.connection.close();
        return;
    }
    this.connection.send(new LoginAccepted(60));
    this.connection.enterPhase(StationProtocol.REPORTING);
    this.stations.ready(this.connection);
}
