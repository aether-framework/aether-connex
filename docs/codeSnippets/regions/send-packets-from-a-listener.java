@Override
public void onLoginAccepted(LoginAccepted answer) {
    try {
        this.connection.send(new Reading(1, -125));
    } catch (IllegalArgumentException tooEarly) {
        this.log.accept(tooEarly.getMessage());
    }
    this.connection.enterPhase(StationProtocol.REPORTING);
    this.connection.send(new Reading(2, -118));
}
