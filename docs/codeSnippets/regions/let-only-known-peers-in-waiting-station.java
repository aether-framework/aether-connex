@Override
public void onLoginAccepted(LoginAccepted answer) {
    this.connection.requestPhase(StationProtocol.REPORTING);
    this.connection.send(new Reading(1, -125));
}
