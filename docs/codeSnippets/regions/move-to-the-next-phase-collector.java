public record CollectorLogin(Connection connection, Consumer<String> log)
        implements LoginListener {

    @Override
    public void onLogin(Login login) {
        if (!login.token().equals("secret")) {
            this.connection.close();
            return;
        }
        this.log.accept(login.station() + " is logged in");
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
    }
}
