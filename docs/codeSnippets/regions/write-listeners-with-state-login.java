public final class LoginSession implements LoginListener {

    static final ConnectionAttributes.Key<String> STATION =
            ConnectionAttributes.Key.of("station", String.class);

    private final Connection connection;
    private final Predicate<Login> known;

    public LoginSession(Connection connection, Predicate<Login> known) {
        this.connection = connection;
        this.known = known;
    }

    @Override
    public void onLogin(Login login) {
        if (!this.known.test(login)) {
            this.connection.close();
            return;
        }
        this.connection.attributes().set(STATION, login.station());
        this.connection.send(new LoginAccepted(60));
        this.connection.enterPhase(StationProtocol.REPORTING);
    }
}
