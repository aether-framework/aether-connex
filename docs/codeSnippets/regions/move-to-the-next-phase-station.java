public record StationLogin(Connection connection, Consumer<String> log)
        implements LoginAnswerListener {

    @Override
    public void onLoginAccepted(LoginAccepted answer) {
        this.connection.enterPhase(StationProtocol.REPORTING);
        this.log.accept("In phase " + this.connection.phase().name());
        this.connection.send(new Reading(1, -125));
    }
}
