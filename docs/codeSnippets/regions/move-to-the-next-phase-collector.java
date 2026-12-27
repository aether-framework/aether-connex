public final class CollectorLogin implements LoginListener {

    private final Connection connection;
    private final Consumer<String> log;
    private boolean decided;

    public CollectorLogin(Connection connection, Consumer<String> log) {
        this.connection = connection;
        this.log = log;
    }

    @Override
    public void onLogin(Login login) {
        if (this.decided) {
            return;
        }
        this.decided = true;
        if (!login.token().equals("secret")) {
            this.connection.close();
            return;
        }
        this.log.accept(login.station() + " is logged in");
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
    }
}
